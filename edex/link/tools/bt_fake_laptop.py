# SPDX-License-Identifier: AGPL-3.0-or-later
"""Test tool, not shipped: the laptop's Bluetooth side for eDEX Link (PROTOCOL §6.2, §10.5), as a virtual
Bluetooth device in the Android emulator's netsim scene, built on Google's Bumble.

It does what edex-linkd's bt.rs + ble.rs do with BlueZ:
  - RFCOMM server on channel 23 with an SDP record for service UUID 8f3c0f5e-…-3c10;
  - L2CAP CoC server on a dynamic LE PSM (the fallback), published in GATT;
  - GATT primary service …3c11 with one read-only characteristic …3c12 = {"v":1,"psm":N};
  - while a pair exists: a BLE advert carrying only service data (UUID …3c11 + the 8-byte rotating id of
    the current 15-minute epoch, no UUID list, exactly like ble.rs), re-advertised on every epoch boundary;
  - bonding (Secure Simple Pairing / LE SC, numeric comparison auto-accepted, the code printed).
Each accepted BT channel is tunnelled byte for byte to FakeLaptop.java's TLS port on localhost, so
FakeLaptop runs TLS 1.3, pairing and the session over Bluetooth just as edex-linkd does over its BT links.

Setup (once): python3 -m venv /tmp/bumble-venv && /tmp/bumble-venv/bin/pip install bumble grpcio protobuf
Run (in FakeLaptop's directory, emulator already running so netsimd is up):
  /tmp/bumble-venv/bin/python -I bt_fake_laptop.py --tcp-port 47830 [--address F0:ED:EA:00:00:01]
      [--pair-id-file pair_id] [--no-rfcomm] [--no-l2cap] [--no-advert] [--keystore bt-keys.json]
then start FakeLaptop with -Dbt=auto (reads ./bt_addr and ./bt_psm written here; or -Dbt=<ADDR> -Dpsm=<PSM>). FakeLaptop writes the pair id to
./pair_id on pairing and deletes it on unpair; this tool advertises only while that file exists and forgets
its bonds when it goes (edex-linkd's bt::forget).
Commands, one per line, appended to ./btcmd: adv on|off | rfcomm on|off | l2cap on|off | forget | drop
(drop = disconnect every Bluetooth connection, like the laptop walking out of range).
"""
import argparse
import asyncio
import hashlib
import hmac
import json
import os
import struct
import sys
import time

from bumble import core, gatt, l2cap, rfcomm
from bumble.core import AdvertisingData, PhysicalTransport
from bumble.device import Device, DeviceConfiguration
from bumble.hci import Address, OwnAddressType
from bumble.keys import JsonKeyStore
from bumble.pairing import PairingConfig, PairingDelegate
from bumble.transport import open_transport

RFCOMM_UUID = "8f3c0f5e-4c1a-4f2b-9d0e-6e1d2a7b3c10"
BLE_SERVICE_UUID = "8f3c0f5e-4c1a-4f2b-9d0e-6e1d2a7b3c11"
BLE_CHAR_UUID = "8f3c0f5e-4c1a-4f2b-9d0e-6e1d2a7b3c12"
RFCOMM_CHANNEL = 23  # bt.rs RFCOMM_CHANNEL
EPOCH_S = 900


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


def rotating_id(pair_id_hex: str, unix_s: int) -> bytes:
    """PROTOCOL §10.5: HMAC-SHA256(pair_id_raw, "edexlink-ble-v1" || u64_be(epoch))[0..8]."""
    key = bytes.fromhex(pair_id_hex)
    return hmac.new(key, b"edexlink-ble-v1" + struct.pack(">Q", unix_s // EPOCH_S), hashlib.sha256).digest()[:8]


def uuid_le_bytes(u: str) -> bytes:
    return bytes(reversed(bytes.fromhex(u.replace("-", ""))))


class Delegate(PairingDelegate):
    """
    DisplayYesNo like eDEX-DE's BlueZ agent: numeric comparison when the phone asks for MITM (an explicit bond,
    BtLink.bond), the code printed and accepted. Without --mitm the peer itself never demands MITM, like BlueZ
    with the profile's require_authentication=false: the encryption-only pairing Android runs for an insecure
    RFCOMM socket is then Just Works (no dialog on the phone). --mitm reproduces a laptop that insists on it.
    """

    def __init__(self):
        super().__init__(io_capability=PairingDelegate.DISPLAY_OUTPUT_AND_YES_NO_INPUT)

    async def accept(self):
        log("PAIRING request: accepted")
        return True

    async def confirm(self, auto=False):
        log(f"PAIRING confirm (auto={auto}): accepted")
        return True

    async def compare_numbers(self, number, digits):
        log(f"PAIRING CODE {number:0{digits}d} (numeric comparison): accepted")
        return True

    async def display_number(self, number, digits):
        log(f"PAIRING DISPLAY {number:0{digits}d}")


class FakeLaptopBt:
    def __init__(self, args):
        self.args = args
        self.device: Device | None = None
        self.psm = 0
        self.adv_on = not args.no_advert
        self.rfcomm_on = not args.no_rfcomm
        self.l2cap_on = not args.no_l2cap
        self.advertising_id: bytes | None = None
        self.no_bond: set[str] = set()

    # ---- tunnel ------------------------------------------------------------------------------------
    async def tunnel(self, kind: str, channel, write, drain, disconnect):
        log(f"{kind}: channel open {channel}")
        try:
            reader, writer = await asyncio.open_connection("127.0.0.1", self.args.tcp_port)
        except OSError as e:
            log(f"{kind}: FakeLaptop unreachable on {self.args.tcp_port}: {e}")
            await disconnect()
            return
        counts = {"up": 0, "down": 0}

        def from_bt(data: bytes):
            counts["up"] += len(data)
            writer.write(data)

        def closed():
            log(f"{kind}: channel closed (phone->laptop {counts['up']} B, laptop->phone {counts['down']} B)")
            writer.close()

        channel.sink = from_bt
        channel.on("close", closed)
        try:
            while True:
                data = await reader.read(4096)
                if not data:
                    log(f"{kind}: FakeLaptop closed the TLS side")
                    break
                counts["down"] += len(data)
                write(data)
                await drain()
        except Exception as e:  # noqa: BLE001
            log(f"{kind}: tunnel error {e!r}")
        try:
            await disconnect()
        except Exception:  # noqa: BLE001
            pass
        writer.close()

    def on_rfcomm(self, dlc: rfcomm.DLC):
        if not self.rfcomm_on:
            log("RFCOMM: refused (rfcomm off)")
            asyncio.get_running_loop().create_task(dlc.disconnect())
            return
        asyncio.get_running_loop().create_task(self.tunnel("RFCOMM", dlc, dlc.write, dlc.drain, dlc.disconnect))

    def on_l2cap(self, ch: l2cap.LeCreditBasedChannel):
        if not self.l2cap_on:
            log("L2CAP: refused (l2cap off)")
            asyncio.get_running_loop().create_task(ch.disconnect())
            return
        asyncio.get_running_loop().create_task(self.tunnel("L2CAP", ch, ch.write, ch.drain, ch.disconnect))

    # ---- advertising -------------------------------------------------------------------------------
    def pair_id(self) -> str | None:
        if self.args.pair_id:
            return self.args.pair_id
        try:
            v = open(self.args.pair_id_file).read().strip()
            return v if len(v) == 64 else None
        except OSError:
            return None

    async def advert_loop(self):
        had_pair = False
        while True:
            pid = self.pair_id() if self.adv_on else None
            if pid is None and had_pair and not self.args.pair_id and not os.path.exists(self.args.pair_id_file):
                had_pair = False
                log("pair gone: forgetting bonds")
                await self.forget()
            want = rotating_id(pid, int(time.time())) if pid else None
            if pid:
                had_pair = True
            if want != self.advertising_id:
                if self.device.is_advertising:
                    await self.device.stop_advertising()
                if want:
                    # Service data keyed by the service UUID, no UUID list (ble.rs), plus flags.
                    adv = bytes(AdvertisingData([
                        (AdvertisingData.FLAGS, bytes([0x06])),
                        (AdvertisingData.SERVICE_DATA_128_BIT_UUID, uuid_le_bytes(BLE_SERVICE_UUID) + want),
                    ]))
                    self.device.advertising_data = adv
                    self.device.scan_response_data = bytes(AdvertisingData([
                        (AdvertisingData.COMPLETE_LOCAL_NAME, self.args.name.encode()),
                    ]))
                    # Public address, like BlueZ without privacy: the phone's L2CAP fallback dials GATT on the same address.
                    await self.device.start_advertising(own_address_type=OwnAddressType.PUBLIC, auto_restart=True)
                    log(f"ADV epoch {int(time.time()) // EPOCH_S} id {want.hex()}")
                else:
                    log("ADV off")
                self.advertising_id = want
            await asyncio.sleep(2)

    def flush_key(self, addr):
        if str(addr) in self.no_bond and self.device.keystore is not None:
            self.no_bond.discard(str(addr))
            async def drop():
                try:
                    await self.device.keystore.delete(str(addr))
                    log(f"link key of {addr} dropped (no-bonding pairing, not persisted)")
                except KeyError:
                    pass  # already gone (unpair forgot it)
            asyncio.get_running_loop().create_task(drop())

    async def forget(self):
        ks = self.device.keystore
        if ks is not None:
            for name, _ in await ks.get_all():
                await ks.delete(name)
                log(f"BOND removed {name}")

    async def drop(self):
        for c in list(self.device.connections.values()):
            log(f"dropping connection {c.peer_address}")
            try:
                await c.disconnect()
            except Exception as e:  # noqa: BLE001
                log(f"drop: {e!r}")

    async def command_loop(self):
        while True:
            await asyncio.sleep(0.7)
            try:
                if not os.path.exists("btcmd") or os.path.getsize("btcmd") == 0:
                    continue
                lines = open("btcmd").read().splitlines()
                open("btcmd", "w").close()
            except OSError:
                continue
            for line in lines:
                a = line.split()
                if not a:
                    continue
                log("CMD", line)
                if a[0] == "adv":
                    self.adv_on = a[1] == "on"
                elif a[0] == "rfcomm":
                    self.rfcomm_on = a[1] == "on"
                elif a[0] == "l2cap":
                    self.l2cap_on = a[1] == "on"
                elif a[0] == "forget":
                    await self.forget()
                elif a[0] == "drop":
                    await self.drop()

    def pairing_config(self, conn):
        # Like the Linux kernel for a BlueZ socket with require_authentication=false: follow the phone's lead
        # (its IO capability response arrives first when it initiates): bond only if it bonds, MITM only if it
        # asks for it (or --mitm).
        req = getattr(conn, "pairing_peer_authentication_requirements", None)
        bonding = True if req is None else req >= 0x02
        mitm = self.args.mitm or (req is not None and bool(req & 0x01))
        log(f"PAIRING config for {conn.peer_address}: phone auth_req={req} -> bonding={bonding} mitm={mitm}")
        # The kernel keeps a no-bonding link key only for that connection (flush_key); Bumble would store it.
        if bonding:
            self.no_bond.discard(str(conn.peer_address))
        else:
            self.no_bond.add(str(conn.peer_address))
        return PairingConfig(sc=True, mitm=mitm, bonding=bonding, delegate=Delegate())

    # ---- main --------------------------------------------------------------------------------------
    async def run(self):
        # Ask netsim for a fixed controller address (its startup Chip message has an address field Bumble
        # doesn't fill); otherwise netsim numbers chips and the address changes after every netsimd restart.
        from bumble.transport import android_netsim as an
        if not getattr(an, "_edex_patched", False):
            orig = an.Chip
            an.Chip = lambda **kw: orig(address=self.args.address, **kw)
            an._edex_patched = True
        spec = f"android-netsim:name={self.args.name}"
        async with await open_transport(spec) as (source, sink):
            config = DeviceConfiguration(name=self.args.name, address=Address(self.args.address))
            config.classic_enabled = True
            config.le_enabled = True
            device = Device.from_config_with_hci(config, source, sink)
            self.device = device
            device.classic_sc_enabled = True
            device.classic_ssp_enabled = True
            device.keystore = JsonKeyStore(namespace=None, filename=self.args.keystore)
            device.pairing_config_factory = self.pairing_config

            # GATT: {"v":1,"psm":N} (filled in once the PSM is known).
            self.char = gatt.Characteristic(
                BLE_CHAR_UUID, gatt.Characteristic.Properties.READ, gatt.Characteristic.READABLE,
                gatt.CharacteristicValue(read=lambda conn: json.dumps({"v": 1, "psm": self.psm}, separators=(",", ":")).encode()),
            )
            device.add_service(gatt.Service(BLE_SERVICE_UUID, [self.char]))

            # RFCOMM + SDP.
            server = rfcomm.Server(device)
            ch = server.listen(self.on_rfcomm, RFCOMM_CHANNEL)
            device.sdp_service_records = {0x00010001: rfcomm.make_service_sdp_records(0x00010001, ch, core.UUID(RFCOMM_UUID))}
            # L2CAP CoC on a dynamic LE PSM.
            l2 = device.create_l2cap_server(spec=l2cap.LeCreditBasedChannelSpec(mtu=2048), handler=self.on_l2cap)
            self.psm = l2.psm

            device.on("connection", lambda c: (log(f"CONN {c.peer_address} transport={c.transport.name}"),
                                               c.on("disconnection", lambda r: (log(f"DISCONN {c.peer_address} reason={r}"), self.flush_key(c.peer_address))),
                                               c.on("pairing", lambda keys: log(f"BONDED {c.peer_address}")),
                                               c.on("pairing_failure", lambda r: log(f"PAIRING FAILED {c.peer_address} {r}"))))
            await device.power_on()
            # edex-linkd never makes the adapter discoverable (a classic inquiry finds nothing); --discoverable to try.
            await device.set_discoverable(self.args.discoverable)
            await device.set_connectable(True)
            addr = str(device.public_address).split("/")[0]
            # netsim hands out the controller address (it changes between runs): FakeLaptop -Dbt=auto reads these.
            open("bt_addr", "w").write(addr)
            open("bt_psm", "w").write(str(self.psm))
            log(f"ADDR {addr}")
            log(f"PSM {self.psm}")
            log(f"RFCOMM channel {ch} uuid {RFCOMM_UUID}; tunnelling to 127.0.0.1:{self.args.tcp_port}")
            await asyncio.gather(self.advert_loop(), self.command_loop())


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--tcp-port", type=int, default=47820, help="FakeLaptop's -Dport")
    p.add_argument("--address", default="F0:ED:EA:00:00:01")
    p.add_argument("--name", default="eDEX-fake-laptop")
    p.add_argument("--pair-id", help="fixed pair id (hex); default: read --pair-id-file")
    p.add_argument("--pair-id-file", default="pair_id")
    p.add_argument("--keystore", default="bt-keys.json")
    p.add_argument("--no-rfcomm", action="store_true")
    p.add_argument("--no-l2cap", action="store_true")
    p.add_argument("--no-advert", action="store_true")
    p.add_argument("--discoverable", action="store_true", help="classic discoverable (edex-linkd isn't)")
    p.add_argument("--mitm", action="store_true", help="demand MITM (numeric comparison) on every pairing")
    args = p.parse_args()
    while True:
        # netsimd restarts whenever an emulator (re)starts and drops every Bumble transport: join again.
        # The controller address may change; ./bt_addr is rewritten and FakeLaptop -Dbt=auto follows it.
        try:
            asyncio.run(FakeLaptopBt(args).run())
        except KeyboardInterrupt:
            sys.exit(0)
        except Exception as e:  # noqa: BLE001
            log(f"transport lost ({e!r}); rejoining netsim in 3 s")
        time.sleep(3)


if __name__ == "__main__":
    main()
