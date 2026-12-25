# Protocol notes (EGLO_ZM_RGB_TW, firmware 3.0.1_1593)

All UUIDs are `00010203-0405-0607-0809-0a0b0c0dXXXX`.

| XXXX | Use |
|---|---|
| `1910` | service |
| `1911` | status (notifications; there is no `0x2902` descriptor) |
| `1912` | commands |
| `1914` | login |

`E(key, block)` is AES-128-ECB with the key, the input **and** the output byte-reversed. Everything is padded with zeros to 16 bytes.

## Login

1. `mix = meshName XOR meshCode` (each padded to 16 bytes).
2. Write to `1914`: `0C`, 8 random bytes `R1`, then the first 8 bytes of `E(R1, mix)`.
3. Write `01` to `1911`, wait about 200 ms, read `1914`.
4. `0D` + 8 bytes `R2` means accepted. `0E` means refused: try again, the bulb may refuse every other login.
5. `sessionKey = E(mix, R1 + R2)`.

## Messages (write to `1912`, 17 bytes)

`type`, then `E(sessionKey, crc + length + content + zeros)`.

- `length` is the number of content bytes.
- `crc` is a reflected CRC-8, polynomial `0x6C`, initial value 0, over `length + content`.

| Message | type | content |
|---|---|---|
| On | `00` | mesh id **big-endian**, `01 06 00 01` |
| Off | `00` | mesh id **big-endian**, `01 06 00 00` |
| Brightness | `00` | mesh id **big-endian**, `01 08 00 04`, level `01`-`FE`, time (2 bytes), `00 00 00` |
| White | `00` | mesh id **big-endian**, `01 00 03 0A`, mireds (2 bytes, 153 cold to 454 warm), time (2 bytes) |
| Colour | `00` | mesh id **big-endian**, `01 00 03 06`, hue `00`-`FE`, saturation `00`-`FE`, time (2 bytes) |
| Ask the state | `02` | `0A`, mesh id **little-endian** |

After the mesh id and `01`, these are plain Zigbee cluster commands: cluster (`0006` on/off, `0008` level, `0300` colour), command, parameters. Times are in tenths of a second and all two-byte values are little-endian. The brightness command also switches the bulb on.

The bulb does the fade by itself, so you can disconnect meanwhile. A fade to level 0 stops at 1 and the bulb stays on: send "off" afterwards.

Leave about 350 ms between two messages.

## State answer (notification on `1911`)

The first byte is the message type. An acknowledgement of type `0B`, full of zeros, arrives **before** the state, which has type `80`: ignore everything else, or you will read "off" while the bulb is on.

Decrypt the 16 bytes after the type. Bytes 0-1 are the mesh id (little-endian). Bit 0 of byte 12 is on/off; the other bits are modes, so test `& 1`, not `== 1`. Byte 13 is the brightness and bytes 14-15 the white in mireds (little-endian).

## Advertising: the state is visible without connecting

Manufacturer data, company id `0x0160`. Observed on this bulb only, offsets after the company id:

| Offset | Content |
|---|---|
| 0-1 | `96 20`, product |
| 2-5 | last four bytes of the MAC, reversed |
| 9-10 | mesh id, little-endian (`00 00` after a reset) |
| 11 | bit 0: on/off, bit 1: colour mode (`00` off, `01` white, `03` colour) |
| 12 | brightness, `01`-`FE` |
| 13-14 | white in mireds, little-endian (`FF FF` in colour mode) |
| 15-16 | hue and saturation (`FF FF` in white mode) |

The advertised device name is the mesh name, or `unpaired` after a reset.
