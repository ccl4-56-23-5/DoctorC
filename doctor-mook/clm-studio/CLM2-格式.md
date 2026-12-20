# CLM 2 与CLM 3加密流式协议

格式版本 2.0，适用于 CLM Studio 和 MookDoctorC。

本协议取代 CLM v1 ZIP 草案。扩展名仍为 .clm。封面、目录和原始音视频全部加密，音视频不转码。v1 需重新封装，不能仅改文件名升级。以下约定足够让其他语言独立实现兼容的读写器。




## 视频章节

Studio 0.2.3+7起，视频章节可有可选对象字段danmaku，位于tracks对应元素内部。format为bilibili-xml，encoding为gzip+base64，cid为XML的chatid字符串，name为原XML文件名，count为d节点数，length为原始字节数，data为原XML经GZip无损压缩后的标准Base64。先认证目录，按章节取值，解压最多16MiB并校验原长度、CID和条数，禁止DTD和外部实体。旧读取器可以忽略该字段。目录仍限制4MiB，不追加分块，不改变媒体偏移和认证规则。

自Studio 0.2.2+6起，tracks按可见顺序记录音视频，每个文件独立占一节。MP4和M4V写video/mp4，MKV写video/x-matroska，WebM写video/webm，MOV写video/quicktime。仅含声音的容器依据实际轨道显示音频界面。分块、偏移、认证与旧音频包一致。

## 数值、字符串与基本限制

- 除 nonce 中的分块序号使用大端外，二进制整数都为无符号小端。
- JSON 使用 UTF-8，无 BOM。
- 块明文上限 C = 65536 字节（64 KiB）；认证标签 T = 16 字节。
- 目录 JSON 明文长度 1–4194304 字节。
- 封面 1–8388608 字节，JPEG/PNG/WebP。
- 音轨数 1–100000；同时受目录 JSON 上限约束。
- 每个数据条目明文长度 1–274877906944 字节（256 GiB）。
- 所有 offset、length 的实现均使用至少 64 位整数，并检查加法溢出。

## 文件头（固定 64 字节）

|偏移|字节数|内容|
|---|---:|---|
|0|8|魔数，十六进制 43 4C 4D 32 45 4E 43 00，即 ASCII CLM2ENC 后接一个 NUL|
|8|4|version = 2|
|12|4|chunkSize = 65536|
|16|4|PBKDF2 iterations = 210000|
|20|4|manifestPlainLength = M|
|24|16|随机 salt|
|40|12|随机 manifestNonce|
|52|12|保留，必须全为零|



文件头后紧跟 M 字节目录密文和 16 字节目录标签。目录 AES-GCM 的 nonce 为 manifestNonce，AAD 为原始 64 字节文件头。输出顺序固定为 ciphertext || tag。认证失败必须报错，禁止继续解码音频。

payloadStart = 64 + M + 16。之后是封面数据、音轨 1、音轨 2……的分块密文，文件末尾不允许额外字节。

## 解密后的目录 JSON

示例只说明结构；offset、length 和 noncePrefix 必须填写真实值。

{
  "format": "clm",
  "version": 2,
  "title": "节目合集",
  "cover": {
    "offset": 0, "length": 55010,
    "noncePrefix": "<8字节的标准Base64>", "mime": "image/jpeg"
  },
  "tracks": [
    { "name": "第001集.mp3", "offset": 55026, "length": 12000000, "noncePrefix": "<另一个8字节的标准Base64>", "mime": "audio/mpeg" }
  ]
}

- cover 的 ordinal = 0；tracks[i] 的 ordinal = i + 1。
- offset 相对于 payloadStart；length 是解密后的原始字节数。
- name 是播放目录显示名称，允许中文，保留后缀以便识别音频类型。
- mime 常用值 audio/mpeg、audio/mp4、audio/aac、audio/wav、audio/flac、audio/ogg；封装支持的原始格式仍受目标设备解码器能力约束。
- encryptedLength(L) = L + ceil(L / 65536) * 16。
- 第一个条目 offset = 0；后一个 offset = 前一个 offset + 前一个 encryptedLength。
- 数据条目按目录顺序连续存储，不能重叠、不能留空洞；最后一个条目结束位置必须等于文件长度。
- 目录显示按文件名自然数字顺序初始化，用户可拖动。达到 100 条时，可识别的集号至少补成三位；封装使用最终显示顺序，源文件不改名。

## 分块加密

条目 E 的第 j 块（j 从 0 开始）：

P = min(65536, E.length - j * 65536)

nonce（12 字节）= E.noncePrefix（8 字节） || uint32-BE(j)

AAD（20 字节）=
  魔数（8字节）
  || uint32-LE(ordinal)
  || uint32-LE(j)
  || uint32-LE(P)

用 K、nonce、AAD 将 P 字节明文 AES-GCM 加密，写 P 字节密文，随后写 16 字节标签。不压缩，不补齐末块。即使条目长度恰好是块大小的整数倍，也不增加空块。

块 j 在文件内的绝对位置 =
  payloadStart + E.offset + j * (65536 + 16)。

最后一块前的每块长度固定，因此任意音频字节位置都能直接定位到对应密文块。

## 校验与实现

- Windows：desktop/ClmV2.cs，系统 AesGcm、Rfc2898DeriveBytes.Pbkdf2。
- Android：ClmContainer.kt、ClmArchive.kt，系统 AES/GCM/NoPadding、PBKDF2WithHmacSHA256。

算法及平台参考：
- NIST GCM 规范：https://csrc.nist.gov/pubs/sp/800/38/d/final
- Android MediaPlayer / MediaDataSource：https://developer.android.com/reference/android/media/MediaPlayer
- Android Os.pread：https://developer.android.com/reference/android/system/Os


## 0.2.4+8 大弹幕目录

桌面和ClmPack先按普通GZip封装。若压缩数据或完整JSON超出4MiB，自动重试LibDeflate.Native 1.19.0的12级GZip，每章选较小的结果。中文目录直接以UTF-8存储。播放器仍按CLM2的gzip+base64读取，无需转换旧包。两轮均超限时停止并提示分卷，不截断XML或覆盖已有文件。Windows x64安装版包含libdeflate.dll及许可，开发构建使用NuGet恢复依赖。

## CLM 3（Studio 0.2.5+9和MookDoctorC 1.2.14+65起）

保留CLM2ENC文件族标识、64字节头、目录上限、密钥派生、AAD和分块认证规则。文件头第8字节起的小端UInt32及目录version必须同时为3。两者不匹配时拒绝。CLM2文件仍使用原读取路径。

按封面、全部媒体、各有弹幕章节的原始XML顺序写入。媒体序号仍为1到N。按章节顺序给存在的弹幕连续分配N+1、N+2等序号，跳过无弹幕章节。偏移量包含前序条目的认证标签。每个XML拥有独立的noncePrefix，按相同规则每64KiB认证，绝不作为视频章节显示。

tracks[i].danmaku保留format、cid、name、count和length，encoding为xml-entry，无data字段。entry对象包含offset、length、noncePrefix、mime，mime固定为application/xml，两个length均为原始字节数。长度和弹幕条数按64位处理，CLM3的XML与媒体共用单条目256GiB的结构上限。播放器检查连续布局和总长度后，仅在切换到对应章节时读取XML，验证认证标签、CID和条数。正文损坏时该章弹幕不可用，媒体独立可读。目录损坏或条目越界则拒绝打开。

正常封装先尝试CLM2普通压缩和高压缩。超限后自动改用CLM3。4MiB仍约束章节索引本身，弹幕正文不再计入。旧版播放器无法读取CLM3。用ClmPack的pack3可强制生成CLM3，pack保持自动选择。

### 容量与播放

CLM2沿用原有兼容范围。CLM3流式读取XML，弹幕增加只会增大数据区和对应计数字段。4MiB仅用于索引，超长标题或极多章节仍受索引及10万章节限制。封装器不会自动分卷、删减正文或覆盖失败前的成品。单份XML的字节数和条数超过CLM2范围时直接切换CLM3。

Mook按选中章节读取，逐块认证并解析，切集可取消旧任务。原始文件保留每条弹幕。仅当可显示弹幕的内存估算超过应用堆上限的六分之一时，播放器对显示缓存等间隔抽样并提示，仍校验全量CID和计数。设备性能、弹幕设置和避让规则影响实际显示。
