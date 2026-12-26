# SPDX-License-Identifier: AGPL-3.0-or-later
# Test tool, not shipped: prints the pairing/auth-related HCI commands and events from an Android btsnoop_hci.log
# (adb root; setprop persist.bluetooth.btsnooplogmode full; restart Bluetooth; pull /data/misc/bluetooth/logs/
# btsnoop_hci.log). Shows who starts authentication and the IO capabilities / auth requirements on each side.
# Usage: python3 btsnoop_auth.py btsnoop_hci.log   (timestamps UTC)
import struct, sys, datetime
f = open(sys.argv[1], 'rb').read()
dl = struct.unpack('>I', f[12:16])[0]; off = 16
names = {0x0411:'AUTH_REQUESTED',0x042B:'IO_CAP_REPLY',0x042C:'USER_CONFIRM_REPLY',0x042D:'USER_CONFIRM_NEG',0x0413:'SET_CONN_ENCRYPTION',0x0405:'CREATE_CONNECTION',0x0409:'ACCEPT_CONN',0x040B:'LINK_KEY_REPLY',0x040C:'LINK_KEY_NEG',0x0434:'IO_CAP_NEG',0x200D:'LE_CREATE_CONN',0x2043:'LE_EXT_CREATE_CONN',0x2019:'LE_START_ENC'}
evn = {0x31:'IO_CAP_REQUEST',0x32:'IO_CAP_RESPONSE',0x33:'USER_CONFIRM_REQUEST',0x36:'SIMPLE_PAIRING_COMPLETE',0x06:'AUTH_COMPLETE',0x08:'ENCRYPTION_CHANGE',0x17:'LINK_KEY_REQUEST',0x18:'LINK_KEY_NOTIFICATION',0x03:'CONNECTION_COMPLETE',0x04:'CONNECTION_REQUEST',0x05:'DISCONNECTION_COMPLETE'}
while off + 24 <= len(f):
    olen, ilen, flags, drops, ts = struct.unpack('>IIIIq', f[off:off+24]); d = f[off+24:off+24+ilen]; off += 24 + ilen
    t = (datetime.datetime(2000,1,1) + datetime.timedelta(microseconds=ts - 0x00E03AB44A676000)).strftime('%H:%M:%S.%f')[:-3] if ts else ''
    if dl == 1002:
        pt, d = d[0], d[1:]
    else:
        pt = {0:2,1:2,2:1,3:4}.get(flags & 3, 0)  # 1001: flags bit1=cmd/evt, bit0=direction
    if pt == 1 and len(d) >= 3:
        op = d[0] | d[1] << 8
        if op in names: print(t, 'CMD', names[op], d[3:].hex())
    elif pt == 4 and len(d) >= 2:
        if d[0] in evn: print(t, 'EVT', evn[d[0]], d[2:].hex())
