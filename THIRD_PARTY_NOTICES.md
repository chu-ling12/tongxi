# 第三方组件与来源

同席应用自身许可见 LICENSE。分发的第三方组件仍适用各自许可，未更改原始版权声明。

| 组件 | 来源 | 许可文件 |
| --- | --- | --- |
| Microsoft OpenJDK 21.0.10+7-LTS x64 | https://learn.microsoft.com/java/openjdk/ | `.tools/jdk21/legal`，GPLv2 with Classpath Exception 及组件条款 |
| CPython embedded 3.12.10 x64 | https://www.python.org/downloads/release/python-31210/ | `runtime/python/LICENSE.txt` |
| llama-cpp-python 0.3.38、llama.cpp | https://github.com/abetlen/llama-cpp-python | `runtime/python/site-packages/llama_cpp_python-0.3.38.dist-info`，MIT |
| Qwen3-4B-Instruct-2507 | https://github.com/QwenLM/Qwen3 | `models/LICENSE-Qwen.txt`，Apache-2.0 |
| Unsloth GGUF Q4_K_M 量化权重 | https://huggingface.co/unsloth/Qwen3-4B-Instruct-2507-GGUF | 模型清单记录版本和 SHA256；非 Qwen 官方 GGUF 文件 |
| NumPy、Jinja2、MarkupSafe、diskcache、typing_extensions | 各组件在 PyPI 的发行版 | `runtime/python/site-packages/*dist-info` 中的许可和元数据 |
| Microsoft Visual C++ x64 应用本地 DLL 14.50.35719.0 | 已安装的 Microsoft 签名版本 | `runtime/native/NOTICE.txt`；适用 Microsoft Redistributable 条款 |
| Spring Boot、SQLite JDBC、MySQL JDBC 等 Java 依赖 | Maven Central 对应坐标见 pom.xml | 可执行 JAR 的 `BOOT-INF/lib` 中各依赖的 LICENSE/NOTICE 与元数据 |

JDK 来自已有本地 Microsoft 发行版的完整运行目录，复制保留 legal、release、conf、lib、bin。VC++ DLL 在封装时逐个验证为有效 Microsoft Authenticode 签名；未进行全局安装。所有分发文件另附 SHA256SUMS.txt。

本包未附带用户密钥、云端账号、下载缓存或开发虚拟环境。模型下载脚本用于可选修复，日常启动不下载任何模型或运行库。
