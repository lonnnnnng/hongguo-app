`bvc2-container-fixture.mp4` 是自生成的 16×16 黑色、5fps、1秒容器测试样本。
生成 AVC MP4 后仅将 sample entry 从 avc1 改为 bvc2、avcC 改为 free；
视频载荷仍为合成 AVC，因此只能验证轨道发现、样本原样交付和 seek，不能用于 BVC2 解码测试。
真实解码通过 Redmi 上的授权剧集样本验收，不把影视内容纳入测试仓库。

原始生成命令：
`ffmpeg -f lavfi -i color=c=black:s=16x16:r=5:d=1 -an -c:v libx264 -g 2 -movflags +faststart fixture.mp4`
