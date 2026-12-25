// Control an EGLO connect.z / AwoX "ZM" bulb over Bluetooth LE from Windows. MIT license, see LICENSE.
//   EgloLamp scan            list nearby AwoX lamps (no login needed)
//   EgloLamp on | off
//   EgloLamp level 1-100 [seconds]          brightness, optionally as a slow fade
//   EgloLamp white 0-100                    0 = cold, 100 = warm
//   EgloLamp color hue(0-360) sat(0-100)
// Your lamp is described in lamp.txt (current folder): MAC, mesh id, mesh name, mesh code, one per line.
using System; using System.Collections.Generic; using System.IO; using System.Linq; using System.Security.Cryptography; using System.Text; using System.Threading;
using Windows.Devices.Bluetooth; using Windows.Devices.Bluetooth.Advertisement; using Windows.Devices.Bluetooth.GenericAttributeProfile;
using Windows.Foundation; using Windows.Storage.Streams;

public static class EgloLamp {
  static T Wait<T>(IAsyncOperation<T> op, int seconds) {
    for (int n = seconds * 50; op.Status == AsyncStatus.Started && n > 0; n--) Thread.Sleep(20);
    if (op.Status != AsyncStatus.Completed) throw new Exception("Bluetooth operation: " + op.Status);
    return op.GetResults();
  }

  // ---- crypto: AES-128-ECB with key, input and output byte-reversed; everything zero-padded to 16 bytes
  static byte[] Pad(byte[] b) { var r = new byte[16]; Array.Copy(b, r, Math.Min(16, b.Length)); return r; }
  static byte[] Encrypt(byte[] key, byte[] block) {
    using (var aes = Aes.Create()) {
      aes.Mode = CipherMode.ECB; aes.Padding = PaddingMode.None; aes.Key = Pad(key).Reverse().ToArray();
      using (var t = aes.CreateEncryptor()) return t.TransformFinalBlock(Pad(block).Reverse().ToArray(), 0, 16).Reverse().ToArray();
    }
  }
  static byte Crc8(IEnumerable<byte> data) {   // reflected, polynomial 0x6C, initial value 0
    int c = 0;
    foreach (var b in data) { c ^= b; for (int i = 0; i < 8; i++) c = (c & 1) != 0 ? (c >> 1) ^ 0x6C : c >> 1; }
    return (byte)c;
  }
  // content = cluster (2 bytes, little-endian), command, parameters: these are Zigbee cluster commands
  static byte[] Packet(byte[] sessionKey, int meshId, byte[] content) {
    var body = new byte[] { (byte)(content.Length + 3), (byte)(meshId >> 8), (byte)meshId, 1 }.Concat(content).ToArray();
    return new byte[] { 0 }.Concat(Encrypt(sessionKey, new[] { Crc8(body) }.Concat(body).ToArray())).ToArray();
  }

  // ---- GATT helpers
  static byte[] Read(GattCharacteristic c) {
    var r = Wait(c.ReadValueAsync(BluetoothCacheMode.Uncached), 8);
    if (r.Status != GattCommunicationStatus.Success) throw new Exception("read: " + r.Status);
    var b = new byte[r.Value.Length]; DataReader.FromBuffer(r.Value).ReadBytes(b); return b;
  }
  static void Write(GattCharacteristic c, byte[] data) {
    var w = new DataWriter(); w.WriteBytes(data);
    var s = Wait(c.WriteValueAsync(w.DetachBuffer(), GattWriteOption.WriteWithResponse), 8);
    if (s != GattCommunicationStatus.Success) throw new Exception("write: " + s);
  }

  static bool Send(ulong mac, int meshId, byte[] nameXorCode, byte[] content) {
    using (var dev = Wait(BluetoothLEDevice.FromBluetoothAddressAsync(mac), 10)) {
      if (dev == null) throw new Exception("lamp not found");
      var svc = Wait(dev.GetGattServicesAsync(BluetoothCacheMode.Uncached), 20).Services.First(s => s.Uuid.ToString().EndsWith("0d1910"));
      try {
        var all = Wait(svc.GetCharacteristicsAsync(BluetoothCacheMode.Uncached), 10).Characteristics;
        Func<string, GattCharacteristic> C = id => all.First(c => c.Uuid.ToString().EndsWith(id));
        for (int login = 0; login < 3; login++) {   // the lamp may refuse every other login
          var random = new byte[8]; using (var g = RandomNumberGenerator.Create()) g.GetBytes(random);
          Write(C("1914"), new byte[] { 0x0C }.Concat(random).Concat(Encrypt(random, nameXorCode).Take(8)).ToArray());
          Write(C("1911"), new byte[] { 1 });
          Thread.Sleep(300);
          var reply = Read(C("1914"));
          if (reply.Length < 9 || reply[0] != 0x0D) { Console.WriteLine("login refused, trying again"); continue; }
          var key = Encrypt(nameXorCode, random.Concat(reply.Skip(1).Take(8)).ToArray());
          Thread.Sleep(350);
          Write(C("1912"), Packet(key, meshId, content));
          Thread.Sleep(300);
          return true;
        }
        return false;
      } finally { svc.Dispose(); }
    }
  }

  static void Scan(int seconds) {
    var names = new Dictionary<ulong, string>(); var data = new Dictionary<ulong, byte[]>();
    var w = new BluetoothLEAdvertisementWatcher { ScanningMode = BluetoothLEScanningMode.Active };
    w.Received += (s, e) => { lock (names) {
      if (!string.IsNullOrEmpty(e.Advertisement.LocalName)) names[e.BluetoothAddress] = e.Advertisement.LocalName;
      foreach (var m in e.Advertisement.ManufacturerData) if (m.CompanyId == 0x0160) {
        var b = new byte[m.Data.Length]; DataReader.FromBuffer(m.Data).ReadBytes(b);
        if (!data.ContainsKey(e.BluetoothAddress) || b.Length >= data[e.BluetoothAddress].Length) data[e.BluetoothAddress] = b;
      } } };
    w.Start(); Thread.Sleep(seconds * 1000); w.Stop();
    lock (names) {
      if (data.Count == 0) Console.WriteLine("no AwoX lamp seen");
      foreach (var d in data) {
        string n; names.TryGetValue(d.Key, out n); var b = d.Value;
        var mac = string.Join(":", Enumerable.Range(0, 6).Select(i => ((d.Key >> (40 - 8 * i)) & 0xFF).ToString("X2")));
        Console.WriteLine(mac + "  mesh name: " + n + (b.Length > 11 ? "  mesh id: " + (b[9] | b[10] << 8) + "  " + ((b[11] & 1) != 0 ? "on" : "off") : "")
          + (b.Length > 14 ? "  level: " + b[12] + "/254  raw: " + BitConverter.ToString(b, 11) : ""));
      }
    }
  }

  public static int Main(string[] a) {
    var cmd = a.Length > 0 ? a[0] : "";
    if (cmd == "scan") { Scan(a.Length > 1 ? int.Parse(a[1]) : 8); return 0; }
    byte[] content;
    try {
      Func<int, int> N = i => int.Parse(a[i]);
      switch (cmd) {
        case "on": case "off": content = new byte[] { 6, 0, (byte)(cmd == "on" ? 1 : 0) }; break;
        case "level":
          int v = Math.Max(3, N(1) * 254 / 100), t = a.Length > 2 ? N(2) * 10 : 2;
          content = new byte[] { 8, 0, 4, (byte)v, (byte)t, (byte)(t >> 8), 0, 0, 0 }; break;
        case "white":
          int m = 153 + 301 * N(1) / 100;
          content = new byte[] { 0, 3, 10, (byte)m, (byte)(m >> 8), 2, 0 }; break;
        case "color": content = new byte[] { 0, 3, 6, (byte)(N(1) * 254 / 360), (byte)(N(2) * 254 / 100), 2, 0 }; break;
        default: throw new FormatException();
      }
    } catch (Exception) { Console.WriteLine("usage: EgloLamp scan | on | off | level 1-100 [seconds] | white 0-100 | color 0-360 0-100"); return 2; }
    if (!File.Exists("lamp.txt")) { Console.WriteLine("lamp.txt not found in the current folder: see lamp.example.txt"); return 2; }
    var l = File.ReadAllLines("lamp.txt").Select(x => x.Trim()).ToArray();
    var name = Pad(Encoding.UTF8.GetBytes(l[2])); var code = Pad(Encoding.UTF8.GetBytes(l[3]));
    var mix = name.Zip(code, (x, y) => (byte)(x ^ y)).ToArray();
    for (int attempt = 1; attempt <= 3; attempt++) {
      try { if (Send(Convert.ToUInt64(l[0].Replace(":", ""), 16), int.Parse(l[1]), mix, content)) { Console.WriteLine("ok: " + cmd); return 0; } }
      catch (Exception e) { Console.WriteLine("attempt " + attempt + ": " + e.GetBaseException().Message); }
      Thread.Sleep(1500);
    }
    return 1;
  }
}
