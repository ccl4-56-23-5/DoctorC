using System.Buffers.Binary;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.IO.Compression;
using System.Xml;
using System.Globalization;
using System.Runtime.InteropServices;

namespace ClmStudio;

public static class ClmV2
{
    public const int ChunkSize = 65536;
    public const int Iterations = 210000;
    public static readonly byte[] Magic = Encoding.ASCII.GetBytes("CLM2ENC\0");
    private sealed record Entry(string Path, string Name, string Mime, long Offset, long Length, byte[] Prefix, byte[]? SourceHash = null);
    private static long StoredLength(long length) => checked(length + ((length + ChunkSize - 1) / ChunkSize) * 16);
    public static readonly string[] MediaExtensions =
    [
        ".mp3", ".m4a", ".aac", ".wav", ".flac", ".ogg", ".opus", ".wma", ".aiff", ".aif",
        ".ape", ".alac", ".ac3", ".amr", ".mp2", ".mka", ".mp4", ".m4v", ".mkv", ".webm", ".mov"
    ];
    private static string Mime(string path) => System.IO.Path.GetExtension(path).ToLowerInvariant() switch
    {
        ".jpg" or ".jpeg" => "image/jpeg", ".png" => "image/png", ".webp" => "image/webp",
        ".mp4" or ".m4v" => "video/mp4", ".mov" => "video/quicktime",
        ".mkv" => "video/x-matroska", ".webm" => "video/webm",
        ".m4a" => "audio/mp4", ".mp3" => "audio/mpeg", ".wav" => "audio/wav",
        ".flac" => "audio/flac", ".ogg" or ".opus" => "audio/ogg", ".aac" => "audio/aac", _ => "application/octet-stream"
    };
    public static Task WriteAsync(string outputPath, string title, IReadOnlyList<AudioTrack> tracks, string coverPath, string passphrase,
        CancellationToken cancellationToken = default, bool separateComments = false) => Task.Run(() => Write(outputPath, title, tracks, coverPath, passphrase, cancellationToken, separateComments), cancellationToken);

    internal static string? Sidecar(string path)
    {
        var xml = Path.ChangeExtension(path, ".xml");
        return Mime(path).StartsWith("video/") && File.Exists(xml) ? xml : null;
    }

    private const int ManifestLimit = 4 * 1024 * 1024;
    private static class DenseGzip
    {
        [DllImport("libdeflate", CallingConvention = CallingConvention.Cdecl)]
        private static extern IntPtr libdeflate_alloc_compressor(int level);
        [DllImport("libdeflate", CallingConvention = CallingConvention.Cdecl)]
        private static extern void libdeflate_free_compressor(IntPtr compressor);
        [DllImport("libdeflate", CallingConvention = CallingConvention.Cdecl)]
        private static extern nuint libdeflate_gzip_compress(IntPtr compressor, byte[] input, nuint length, [Out] byte[] output, nuint capacity);

        public static byte[] Smaller(byte[] xml, byte[] normal)
        {
            var handle = libdeflate_alloc_compressor(12);
            if (handle == IntPtr.Zero) throw new OutOfMemoryException();
            try
            {
                var result = new byte[normal.Length - 1];
                var n = libdeflate_gzip_compress(handle, xml, (nuint)xml.Length, result, (nuint)result.Length);
                return n == 0 ? normal : result[..checked((int)n)];
            }
            finally { libdeflate_free_compressor(handle); }
        }
    }

    private sealed class NeedsExternal : Exception { }
    private sealed class DirectoryFull : Exception { }

    private static object? Comments(string path, HashSet<long> ids, ref long budget, bool dense, Func<string, long, byte[], object>? external, CancellationToken token)
    {
        if (Sidecar(path) is not string xml) return null;
        using var source = File.OpenRead(xml);
        var length = source.Length;
        if (length is < 1 or > 274877906944L) throw new InvalidDataException($"弹幕文件大小异常：{xml}");
        if (external == null && length > 16777216) throw new NeedsExternal();
        // CLM3 validates and hashes the same stream, without building a DOM or a full XML buffer.
        using var digest = SHA256.Create();
        using var hashing = new CryptoStream(source, digest, CryptoStreamMode.Read, leaveOpen: true);
        using var reader = XmlReader.Create(hashing, new XmlReaderSettings
        {
            DtdProcessing = DtdProcessing.Prohibit, XmlResolver = null, IgnoreComments = true
        }, xml);
        if (reader.MoveToContent() != XmlNodeType.Element || reader.Name != "i")
            throw new InvalidDataException($"B站弹幕根节点错误：{xml}");
        long count = 0;
        string? cid = null;
        reader.Read();
        while (!reader.EOF)
        {
            token.ThrowIfCancellationRequested();
            if (reader.NodeType == XmlNodeType.Element && reader.Depth == 1)
            {
                if (reader.Name == "chatid")
                {
                    if (cid != null) throw new InvalidDataException($"B站分P编号重复：{xml}");
                    cid = reader.ReadElementContentAsString().Trim();
                    continue;
                }
                if (reader.Name == "d")
                {
                    var p = reader.GetAttribute("p")?.Split(',');
                    if (p == null || p.Length < 4 || !double.TryParse(p[0], NumberStyles.Float,
                        CultureInfo.InvariantCulture, out var time) || !double.IsFinite(time) || time < 0)
                        throw new InvalidDataException($"弹幕时间或格式错误：{xml}");
                    count++;
                }
            }
            reader.Read();
        }
        if (!long.TryParse(cid, out var id) || id <= 0 || !ids.Add(id))
            throw new InvalidDataException($"B站分P编号缺失、无效或重复：{xml}");
        if (count == 0) throw new InvalidDataException($"弹幕为空：{xml}");
        if (external != null)
            return new { format = "bilibili-xml", encoding = "xml-entry", cid, count,
                name = Path.GetFileName(xml), length, entry = external(xml, length, digest.Hash!) };
        if (count > 100000) throw new NeedsExternal();
        source.Position = 0;
        var bytes = new byte[length];
        source.ReadExactly(bytes);
        if (!SHA256.HashData(bytes).SequenceEqual(digest.Hash!)) throw new IOException("弹幕发生变化");
        using var buffer = new MemoryStream();
        using (var gzip = new GZipStream(buffer, CompressionLevel.Optimal, true)) gzip.Write(bytes);
        var data = buffer.ToArray();
        if (dense) data = DenseGzip.Smaller(bytes, data);
        budget -= ((data.LongLength + 2) / 3) * 4;
        if (budget < 0) throw new DirectoryFull();
        return new { format = "bilibili-xml", encoding = "gzip+base64", cid, count,
            name = Path.GetFileName(xml), length = bytes.Length, data };
    }

    private static void Write(string outputPath, string title, IReadOnlyList<AudioTrack> tracks, string coverPath, string passphrase, CancellationToken cancellationToken, bool separateComments)
    {
        ArgumentException.ThrowIfNullOrEmpty(passphrase);
        if (tracks.Count is < 1 or > 100000) throw new InvalidOperationException("章节数量应为 1–100000。");
        if (!File.Exists(coverPath)) throw new FileNotFoundException("找不到封面。", coverPath);
        var coverLength = new FileInfo(coverPath).Length;
        if (coverLength is < 1 or > 8388608) throw new InvalidOperationException("封面大小应为 1 字节至 8 MB。");
        var extension = System.IO.Path.GetExtension(coverPath).ToLowerInvariant();
        if (extension is not (".jpg" or ".jpeg" or ".png" or ".webp")) throw new InvalidOperationException("封面支持 JPEG、PNG、WebP。");
        var salt = RandomNumberGenerator.GetBytes(16);
        var manifestNonce = RandomNumberGenerator.GetBytes(12);
        var prefixes = new HashSet<string> { Convert.ToHexString(manifestNonce.AsSpan(0, 8)) };
        byte[] Prefix()
        {
            byte[] p;
            do { p = RandomNumberGenerator.GetBytes(8); } while (!prefixes.Add(Convert.ToHexString(p)));
            return p;
        }
        long offset = 0;
        var entries = new List<Entry>();
        void Add(string path, string name)
        {
            var length = new FileInfo(path).Length;
            if (length <= 0 || length > 274877906944L) throw new InvalidOperationException("章节长度超限：" + name);
            entries.Add(new Entry(path, name, Mime(path), offset, length, Prefix()));
            offset = checked(offset + StoredLength(length));
        }
        Add(coverPath, "cover");
        foreach (var track in tracks) Add(track.Path, EpisodeNames.Format(track.Name, tracks.Count >= 100));
        object Meta(Entry e) => new { offset = e.Offset, length = e.Length, noncePrefix = Convert.ToBase64String(e.Prefix), mime = e.Mime };
        var media = entries.Skip(1).ToArray();
        object AppendComments(string xml, long length, byte[] hash)
        {
            var e = new Entry(xml, Path.GetFileName(xml), "application/xml", offset, length, Prefix(), hash);
            entries.Add(e);
            offset = checked(offset + StoredLength(length));
            return Meta(e);
        }
        uint version = 2;
        byte[] Manifest(bool dense)
        {
            var ids = new HashSet<long>();
            long budget = ManifestLimit;
            object? ReadComments(string path)
            {
                cancellationToken.ThrowIfCancellationRequested();
                return Comments(path, ids, ref budget, dense, version == 3 ? AppendComments : null, cancellationToken);
            }
            var json = JsonSerializer.SerializeToUtf8Bytes(new
            {
                format = "clm", version, title, cover = Meta(entries[0]),
                tracks = media.Select(e => new { name = e.Name, offset = e.Offset, length = e.Length,
                    noncePrefix = Convert.ToBase64String(e.Prefix), mime = e.Mime, danmaku = ReadComments(e.Path) })
            }, new JsonSerializerOptions {
                Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
                DefaultIgnoreCondition = System.Text.Json.Serialization.JsonIgnoreCondition.WhenWritingNull
            });
            if (json.Length > ManifestLimit) throw new DirectoryFull();
            return json;
        }
        byte[] ExternalManifest()
        {
            version = 3;
            try { return Manifest(false); }
            catch (DirectoryFull) { throw new InvalidOperationException("独立存放弹幕后章节索引仍超过4MiB，请减少章节数或缩短标题。"); }
        }
        byte[] BuildManifest()
        {
            if (separateComments) return ExternalManifest();
            try { return Manifest(false); }
            catch (DirectoryFull)
            {
                try { return Manifest(true); }
                catch (DirectoryFull) { return ExternalManifest(); }
            }
        }
        byte[] manifest;
        try { manifest = BuildManifest(); }
        catch (NeedsExternal) { manifest = ExternalManifest(); }
        var header = new byte[64];
        Magic.CopyTo(header, 0);
        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(8), version);
        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(12), ChunkSize);
        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(16), Iterations);
        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(20), (uint)manifest.Length);
        salt.CopyTo(header, 24); manifestNonce.CopyTo(header, 40);
        var key = Rfc2898DeriveBytes.Pbkdf2(passphrase, salt, Iterations, HashAlgorithmName.SHA256, 32);
        var temporary = outputPath + ".building-" + Guid.NewGuid().ToString("N");
        try
        {
            using var aes = new AesGcm(key, 16);
            using (var output = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None, 1024 * 1024))
            {
                output.Write(header);
                var encryptedManifest = new byte[manifest.Length];
                var tag = new byte[16];
                aes.Encrypt(manifestNonce, manifest, encryptedManifest, tag, header);
                output.Write(encryptedManifest); output.Write(tag);
                var plain = new byte[ChunkSize];
                var encrypted = new byte[ChunkSize];
                for (var ordinal = 0; ordinal < entries.Count; ordinal++)
                {
                    var entry = entries[ordinal];
                    using var source = new FileStream(entry.Path, FileMode.Open, FileAccess.Read, FileShare.Read, ChunkSize);
                    using var digest = entry.SourceHash == null ? null : IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
                    long remaining = entry.Length;
                    uint index = 0;
                    while (remaining > 0)
                    {
                        cancellationToken.ThrowIfCancellationRequested();
                        var count = (int)Math.Min(ChunkSize, remaining);
                        source.ReadExactly(plain.AsSpan(0, count));
                        digest?.AppendData(plain, 0, count);
                        var nonce = new byte[12];
                        entry.Prefix.CopyTo(nonce, 0);
                        BinaryPrimitives.WriteUInt32BigEndian(nonce.AsSpan(8), index);
                        var aad = new byte[20];
                        Magic.CopyTo(aad, 0);
                        BinaryPrimitives.WriteUInt32LittleEndian(aad.AsSpan(8), (uint)ordinal);
                        BinaryPrimitives.WriteUInt32LittleEndian(aad.AsSpan(12), index);
                        BinaryPrimitives.WriteUInt32LittleEndian(aad.AsSpan(16), (uint)count);
                        aes.Encrypt(nonce, plain.AsSpan(0, count), encrypted.AsSpan(0, count), tag, aad);
                        output.Write(encrypted.AsSpan(0, count)); output.Write(tag);
                        remaining -= count; index++;
                    }
                    if (digest != null && !digest.GetHashAndReset().SequenceEqual(entry.SourceHash!))
                        throw new IOException("封装过程中弹幕变化：" + entry.Name);
                    if (source.ReadByte() != -1) throw new IOException("封装过程中源文件长度变化：" + entry.Name);
                }
                CryptographicOperations.ZeroMemory(plain);
                output.Flush(true);
            }
            File.Move(temporary, outputPath, true);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(key);
            if (File.Exists(temporary)) File.Delete(temporary);
        }
    }
}
