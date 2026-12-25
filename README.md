# EGLO-ZM-RGB-TW – local Bluetooth control

Control an **EGLO connect.z / AwoX** bulb (on/off, brightness, white, colour) over Bluetooth LE, directly from your own app or PC: no hub, no Zigbee gateway, no cloud once it is set up. The bulb stays in the AwoX HomeControl phone app.

🇫🇷 [Version française plus bas](#en-français)

## What was tested

| | |
|---|---|
| Bulb | `EGLO_ZM_RGB_TW` ("EGLO Zigbee RGB+TW"), firmware `3.0.1_1593`, hardware `4.60` |
| Android | On/off/toggle from an Android 11 TV, in a home-made launcher. `android/EgloLamp.java` is a simplified version of that code: **it compiles, but this exact file has not been run on a device** |
| Windows 11 | `windows/EgloLamp.cs`: tested on a real bulb, see [Test notes](#test-notes) |

One bulb, one home. Other ZM models probably work the same way, but that is not verified. The Windows tool does everything; the Android class only does on/off, but the messages for the rest are in [PROTOCOL.md](PROTOCOL.md).

## Why the usual projects fail on this bulb

Projects made for older AwoX Bluetooth bulbs use the same **login**, but the ZM bulbs expect a different **command format**. The classic commands do not work.

## 1. Get the four values for your bulb

You need the MAC address, the mesh id, the mesh name and the mesh code.

1. Add the bulb to the **AwoX HomeControl** app, as usual.
2. The code is stored in **your own** AwoX account. [Fabold361's `get_awox_mesh.py`](https://github.com/Fabold361/esp32-eglo-homekit-bridge#step-2--get-your-lamp-data) reads it. Use the credential whose service is `zigbee`.
3. Copy `lamp.example.txt` to `lamp.txt` and put your values in it, one per line.

**Keep `lamp.txt` private**: whoever has it, and is within range, can control your bulb. It is in `.gitignore`. Only do this with bulbs you own.

If you remove the bulb from the app and add it again, the values can change.

## 2. Try it from Windows

Nothing to install; it uses the C# compiler that ships with Windows.

```powershell
powershell -ExecutionPolicy Bypass -File windows\build.ps1
windows\EgloLamp.exe scan
windows\EgloLamp.exe on
windows\EgloLamp.exe off
windows\EgloLamp.exe level 30          # brightness 1-100
windows\EgloLamp.exe level 1 60        # slow fade over 60 seconds
windows\EgloLamp.exe white 80          # 0 = cold, 100 = warm
windows\EgloLamp.exe color 240 100     # hue 0-360, saturation 0-100
```

Run it from the folder that contains `lamp.txt`. Close the phone app first: the bulb accepts **one connection at a time**.

## 3. Use it from Android

Add `android/EgloLamp.java` to your project (add your `package` line), then:

```java
// true = on, false = off, null = toggle
EgloLamp.send(context, mac, meshId, meshName, meshCode, null, (ok, isOn) -> { /* update your button */ });
```

Up to Android 11 it needs `BLUETOOTH` and `BLUETOOTH_ADMIN`. It never scans, so it does not need the location permission. Android 12+ needs `BLUETOOTH_CONNECT`, which was not tested.

## Tips to make it fast

- Connecting takes 1 to 3 seconds. Connect as soon as the button is *focused*, not when it is pressed.
- Keep the connection for about 10 seconds after an order, then release it for the phone.
- The bulb may refuse every other login. Ask again on the **same** connection instead of reconnecting.
- Android error 133 is common when another Bluetooth device is connecting at the same moment. Just retry.

## Careful after a fade

After a fade down to the minimum, the bulb **remembers that level**: a plain "on" brings it back almost dark. Turn it on with a `level` command instead, which also switches it on. In my test, changing the level while the bulb was off was ignored.

## Protocol

See [PROTOCOL.md](PROTOCOL.md).

## Do not

- **Migrate the bulb to Matter** hoping to make this easier: it moves to Matter over Thread, which needs a Thread border router.
- Count on the factory name and password (`unpaired` / `1234`): the one login I tried on this bulb after a reset was refused.

## Credits

This builds on the work of others, all under the MIT license:

- [paul-schoettl/awox-mesh](https://github.com/paul-schoettl/awox-mesh): the ZM command format
- [Fabold361/esp32-eglo-homekit-bridge](https://github.com/Fabold361/esp32-eglo-homekit-bridge): Connect-Z on/off and credentials
- [Leiaz/python-awox-mesh-light](https://github.com/Leiaz/python-awox-mesh-light): the original login

Written with the help of Claude (Anthropic). Not affiliated with EGLO or AwoX.

## Test notes

- `EgloLamp.exe scan` found the bulb, its mesh name, mesh id and on/off state.
- `EgloLamp.exe on` was accepted by the bulb, which was already on. The first attempt failed while connecting and the automatic retry worked.
- `level`, `white`, `color` and a 15-second fade were each confirmed by the bulb's advertising data.
- An earlier version of the same Windows code switched the bulb off and on again, confirmed by the state in its advertising data.
- The state is read from the message of type `80` only; an earlier version of the Android class also accepted the acknowledgement sent just before it, and could read "off" by mistake.
- On the TV, on/off/toggle was used with the remote control, and the state was read back from the bulb.

---

## En français

Ce projet permet de commander une ampoule **EGLO connect.z / AwoX** en Bluetooth (marche, intensité, blanc, couleurs), depuis un PC ou une appli Android, sans boîtier. L'ampoule reste dans l'appli AwoX HomeControl.

1. **Ajoute l'ampoule dans AwoX HomeControl**, comme d'habitude.
2. **Récupère ses 4 valeurs** (adresse MAC, numéro, nom et code du réseau) dans ton propre compte AwoX, avec [l'outil de Fabold361](https://github.com/Fabold361/esp32-eglo-homekit-bridge#step-2--get-your-lamp-data). Prends le code du service `zigbee`.
3. **Copie `lamp.example.txt` en `lamp.txt`** et mets-y tes valeurs, une par ligne. Ne partage jamais ce fichier.
4. **Ferme l'appli du téléphone** : l'ampoule n'accepte qu'un appareil à la fois.
5. **Essaie depuis Windows** avec les commandes de la partie 2, ou ajoute `android/EgloLamp.java` à ton appli (marche et arrêt seulement).

Après un fondu jusqu'au minimum, rallume-la avec `level 100` : avec un simple `on`, elle repart presque noire.

Testé avec une seule ampoule (`EGLO_ZM_RGB_TW`, version 3.0.1). Ne la passe pas en Matter : il faudrait un boîtier Thread.
