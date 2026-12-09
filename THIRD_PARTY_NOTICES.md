# Third-party notices

Kestrel is MIT-licensed (see `LICENSE`). It builds on the work of these projects:

## llama.cpp (MIT)

- Source: https://github.com/ggml-org/llama.cpp
- Built from source for `arm64-v8a` by `native-build/build-native.yml`; ships as `libllama.so` / `libggml*.so`.
- Copyright (c) 2023-2026 The ggml authors
- Licensed under the MIT License: https://github.com/ggml-org/llama.cpp/blob/master/LICENSE

## NanoHTTPD (BSD 3-Clause)

- Source: https://github.com/NanoHttpd/nanohttpd
- Used as `org.nanohttpd:nanohttpd:2.3.1` for the embedded HTTP server.
- Copyright NanoHTTPD contributors
- Licensed under the BSD 3-Clause ("Modified BSD") licence: https://github.com/NanoHttpd/nanohttpd

## Vulkan-Headers (Apache-2.0)

- Source: https://github.com/KhronosGroup/Vulkan-Headers
- Build-time dependency of the optional Vulkan GPU backend; headers only, no code shipped.
- Copyright (c) 2015-2026 The Khronos Group Inc.
- Licensed under the Apache License, Version 2.0: https://github.com/KhronosGroup/Vulkan-Headers/blob/main/LICENSE.md

## AndroidX, Kotlin (Apache-2.0)

- `androidx.core:core-ktx`, `androidx.appcompat:appcompat` and the Kotlin standard library are licensed under the Apache License, Version 2.0 by the Android Open Source Project / JetBrains.
- `org.json` is part of the Android platform, not a bundled dependency.

Model weights downloaded by users (GGUF files from Hugging Face) carry their own licences — check each model's page before use.