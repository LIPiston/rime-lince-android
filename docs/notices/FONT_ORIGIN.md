# Font module provenance

导航：[文档索引](../DOCUMENTATION.zh-CN.md) · [许可总览](../CREDITS.zh-CN.md)

This module adds named font sets, ordered Unicode-range fallback faces, and self-contained font-set archives. Its role model and ordered fallback behavior are adapted from [SandyYuR's implementation at commit 88a664d46ba82712d5457d86c037629c478b042c](https://github.com/SandyYuR/Zhongzhou-Goose/tree/88a664d46ba82712d5457d86c037629c478b042c); see the [LGPL-2.1-or-later license at that commit](https://github.com/SandyYuR/Zhongzhou-Goose/blob/88a664d46ba82712d5457d86c037629c478b042c/LICENSE). The repository was previously named SandyYuR/fcitx5-android.

The inherited notice credits the Android settings and storage integration to the Tigcitr implementation. This attribution is retained. Its exact repository, source revision, original copyright notice and applicable license have not yet been recovered; the name alone is not evidence of a license grant. The integration was adjusted to use Zhongzhou-Goose's `UserConfigFiles`, `ConfigProviders`, `FontProviders`, theme binding, and Material settings entry points. The retained Android history records the font/theme import at commit `92f2018915e8b76636a5ba766dcf646ff292bbf8` (upstream PR #80); that import commit does not establish the earlier source's permission.

No third-party font binary or font sample asset is bundled by this change. Imported fonts remain user-provided files in the app-owned font directory and are included in an archive only when a user explicitly exports or shares a font set.

Before public distribution, recover the missing Tigcitr provenance and original notices, or replace the affected implementation with independently sourced code. This notice is bundled at `assets/bundled/project-licenses/FONT_ORIGIN.md`; [source delivery](SOURCE_DELIVERY.md) remains a separate obligation.
