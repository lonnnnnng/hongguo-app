`bvc2-container-fixture.mp4` 是自生成的 16×16 黑色、5fps、1秒容器测试样本。
生成 AVC MP4 后仅将 sample entry 从 avc1 改为 bvc2、avcC 改为 free；
视频载荷仍为合成 AVC，因此只能验证轨道发现、样本原样交付和 seek，不能用于 BVC2 解码测试。
真实解码通过 Redmi 上的授权剧集样本验收，不把影视内容纳入测试仓库。

`hevc-cache-fixture.mp4` 是自生成的 64×32 HEVC/H.265、2fps、1秒 MP4，像素比例为 2:1，
索引位于媒体数据后。它只用于验证 MP4 Extractor 的轨道尺寸与尾部索引读取，不验证设备 HEVC 解码。

`audio-cache-fixture.mp4` 是自生成的短 AAC-only MP4，用于确认尺寸探测在没有视频轨道时返回空值。

新增样本生成命令（只在生成样本时需要本机 ffmpeg；App 和测试运行不依赖它）：

```sh
ffmpeg -f lavfi -i color=c=black:s=64x32:r=2:d=1 -vf setsar=2/1 -an -c:v libx265 -x265-params pools=1:frame-threads=1:log-level=error -tag:v hvc1 -map_metadata -1 hevc-cache-fixture.mp4
ffmpeg -f lavfi -i anullsrc=r=8000:cl=mono -t 0.1 -c:a aac -map_metadata -1 audio-cache-fixture.mp4
```

原始生成命令：
`ffmpeg -f lavfi -i color=c=black:s=16x16:r=5:d=1 -an -c:v libx264 -g 2 -movflags +faststart fixture.mp4`
