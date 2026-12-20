using System.Buffers.Binary;
using System.IO;
using System.IO.Compression;
using System.Security.Cryptography;
using System.Text.Json;
using System.Xml.Linq;
using ClmStudio;

class Check
{
    static void Require(bool ok) { if (!ok) throw new InvalidDataException(); }
    [STAThread]
    static void Main(string[] args)
    {
        if (args[0] == "cover")
        {
            CoverBadge.Save(CoverBadge.Compose(args[1], args[2]), args[3]);
            return;
        }
        if (args[0] == "test")
        {
            var dir = Directory.CreateTempSubdirectory();
            try
            {
                string Fixture(string name, string text)
                {
                    var path = Path.Combine(dir.FullName, name);
                    File.WriteAllText(path, text);
                    return path;
                }
                var cover = Fixture("test.png", "cover");
                var tracks = new[] { "10.mp4", "2.mp4", "3.mp3", "1.mp4" }
                    .Select(x => new AudioTrack(Fixture(x, x))).ToArray();
                string Xml(string name, int id) => Fixture(name, $"<i><chatid>{id}</chatid><d p='0,1,25,1'>ok</d></i>");
                Xml("10.xml", 10); Xml("2.xml", 2);
                string file = Path.Combine(dir.FullName, "sample.clm");
                void Write() => ClmV2.WriteAsync(file, "test", tracks, cover, "fixture").GetAwaiter().GetResult();
                Write();
                Verify(file, cover, tracks.Select(t => t.Path).ToArray(), "fixture");
                foreach (var body in new[] { "<i/>", "<i><chatid>2</chatid><d p='0,1,2,3'>x</d></i>" })
                {
                    Fixture("10.xml", body);
                    try { Write(); throw new Exception("invalid XML accepted"); }
                    catch (InvalidDataException) { }
                }
                // Force the retry with a deterministic, compressible XML larger than the
                // normal directory budget. Verify every original byte after reopening.
                var xml = new System.Text.StringBuilder("<i><chatid>10</chatid>");
                var rng = new Random(123);
                var raw = new byte[32];
                using var normal = new MemoryStream();
                int rows = 0;
                do
                {
                    for (int j = 0; j < 1000; j++)
                    {
                        rng.NextBytes(raw);
                        xml.Append($"<d p='0,1,25,1'>{Convert.ToHexString(raw)}</d>");
                    }
                    rows += 1000;
                    if (rows < 70000) continue;
                    normal.SetLength(0);
                    using (var gz = new GZipStream(normal, CompressionLevel.Optimal, true))
                        gz.Write(System.Text.Encoding.UTF8.GetBytes(xml.ToString() + "</i>"));
                } while (normal.Length <= 3145728 && rows < 99000);
                Require(normal.Length > 3145728);
                Fixture("10.xml", xml.ToString() + "</i>");
                Write();
                Verify(file, cover, tracks.Select(t => t.Path).ToArray(), "fixture");
                Fixture("2.xml", xml.ToString().Replace("<chatid>10", "<chatid>2") + "</i>");
                Write();
                Require(BitConverter.ToInt32(File.ReadAllBytes(file),8)==3);
                Verify(file, cover, tracks.Select(t => t.Path).ToArray(), "fixture");
                var saved = SHA256.HashData(File.ReadAllBytes(file));
                Fixture("2.xml","<i/>");
                try { Write(); throw new Exception("bad XML accepted"); }
                catch (InvalidDataException) { }
                Require(saved.SequenceEqual(SHA256.HashData(File.ReadAllBytes(file))));
                // Even one track can exceed both old per-episode limits.
                File.Delete(Path.Combine(dir.FullName, "2.xml"));
                using (var big = File.CreateText(Path.Combine(dir.FullName, "10.xml")))
                {
                    big.Write("<i><chatid>10</chatid>");
                    for (int n = 0; n < 125000; n++)
                        big.Write($"<d p='{n},1,25,1'>{new string('a', 126)}</d>");
                    big.Write("</i>");
                }
                Write();
                Require(BitConverter.ToInt32(File.ReadAllBytes(file),8)==3);
                Verify(file, cover, tracks.Select(t => t.Path).ToArray(), "fixture");
                Console.WriteLine("PASS");
            }
            finally { dir.Delete(true); }
            return;
        }
        Verify(args[1], args[2], Directory.GetFiles(args[3], "*.mp4").Order(StringComparer.Ordinal).ToArray(),
            Environment.GetEnvironmentVariable("CLM_CONTENT_PASSPHRASE"));
    }
    static void Verify(string file, string cover, string[] paths, string password)
    {
        using var input = File.OpenRead(file);
        using var reader = new BinaryReader(input);
        var header = reader.ReadBytes(64);
        var size = BitConverter.ToInt32(header, 20);
        Require(size is > 0 and <= 4194304);
        using var aes = new AesGcm(Rfc2898DeriveBytes.Pbkdf2(password, header[24..40], 210000, HashAlgorithmName.SHA256, 32), 16);
        var json = new byte[size];
        aes.Decrypt(header[40..52], reader.ReadBytes(size), reader.ReadBytes(16), json, header);
        using var doc = JsonDocument.Parse(json);
        var tracks = doc.RootElement.GetProperty("tracks");
        Require(tracks.GetArrayLength() == paths.Length);
        Console.WriteLine($"manifest={size}");
        var start = input.Position;
        var plain = new byte[65536];
        var version = BitConverter.ToInt32(header,8);
        Require(version is 2 or 3 && doc.RootElement.GetProperty("version").GetInt32()==version);
        var extra = new List<(JsonElement Meta, string Path)>();
        for (int i = 0; i <= paths.Length + extra.Count; i++)
        {
            var entry = i > paths.Length ? extra[i-paths.Length-1].Meta : i == 0 ? doc.RootElement.GetProperty("cover") : tracks[i-1];
            var source = i > paths.Length ? extra[i-paths.Length-1].Path : i == 0 ? cover : paths[i-1];
            if (i > 0 && i <= paths.Length) Require(entry.GetProperty("name").GetString() == Path.GetFileName(source));
            Require(input.Position - start == entry.GetProperty("offset").GetInt64());
            var nonce = new byte[12];
            entry.GetProperty("noncePrefix").GetBytesFromBase64().CopyTo(nonce, 0);
            var aad = new byte[20];
            Array.Copy(header, aad, 8);
            BitConverter.GetBytes(i).CopyTo(aad, 8);
            using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
            long left = entry.GetProperty("length").GetInt64();
            for (int j = 0; left > 0; j++)
            {
                int n = (int)Math.Min(left, 65536);
                BinaryPrimitives.WriteInt32BigEndian(nonce.AsSpan(8), j);
                BitConverter.GetBytes(j).CopyTo(aad, 12);
                BitConverter.GetBytes(n).CopyTo(aad, 16);
                aes.Decrypt(nonce, reader.ReadBytes(n), reader.ReadBytes(16), plain.AsSpan(0,n), aad);
                hash.AppendData(plain, 0, n);
                left -= n;
            }
            using var original = File.OpenRead(source);
            Require(SHA256.HashData(original).SequenceEqual(hash.GetHashAndReset()));
            if (i > paths.Length) continue;
            var xml = Path.ChangeExtension(source, ".xml");
            if (i == 0 || !File.Exists(xml)) { Require(!entry.TryGetProperty("danmaku", out _)); continue; }
            var dm = entry.GetProperty("danmaku");
            Require(dm.GetProperty("length").GetInt64()==new FileInfo(xml).Length);
            if (version == 3)
            {
                Require(dm.GetProperty("encoding").GetString()=="xml-entry" && !dm.TryGetProperty("data", out _));
                extra.Add((dm.GetProperty("entry"),xml));
            }
            else
            {
                using var gzip = new GZipStream(new MemoryStream(dm.GetProperty("data").GetBytesFromBase64()), CompressionMode.Decompress);
                Require(SHA256.HashData(gzip).SequenceEqual(SHA256.HashData(File.ReadAllBytes(xml))));
            }
            var root = XElement.Load(xml);
            Require(dm.GetProperty("name").GetString() == Path.GetFileName(xml));
            Require(dm.GetProperty("cid").GetString() == root.Element("chatid").Value);
            Require(dm.GetProperty("count").GetInt32() == root.Elements("d").Count());
            Console.WriteLine($"{i} {root.Element("chatid").Value} {root.Elements("d").Count()} OK");
        }
        Require(input.Position == input.Length);
    }
}
