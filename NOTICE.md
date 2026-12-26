# Credits

Cubature is an independently maintained fork of CubicChunks. Fork changes
copyright (c) 2026 Orthrus Research. Existing component terms below remain
in force; Riven's license does not replace them. See `MODIFICATIONS.md`
for modification dates, scope and corresponding-source instructions.

## Async chunk loading
The asynchronous chunk loading executor code in `io.github.opencubicchunks.cubicchunks.core.server.chunkio.async.forge` is based on parts of
[MinecraftForge](https://github.com/MinecraftForge/MinecraftForge) and licensed under the
[GNU Lesser General Public License v2.1](http://www.gnu.org/licenses/lgpl-2.1.html):
  - [Original license text](https://github.com/MinecraftForge/MinecraftForge/blob/279380b4f1aa02a4df5e2b323c11ca6ab1531431/LICENSE-new.txt)
  - [Original sources](https://github.com/MinecraftForge/MinecraftForge/tree/279380b4f1aa02a4df5e2b323c11ca6ab1531431/src/main/java/net/minecraftforge/common/chunkio)

The full license is packaged as `META-INF/licenses/forge/LGPL-2.1.txt`.
Modifications and the additional helpers in this package retain those terms.

## Region storage (orthlib-storage)
Worlds saved as `cubature:regions` are written by the `dev.orthlib.storage` classes of
[OrthLib](https://github.com/orthrus-research/OrthLib), embedded unchanged and licensed under the
Apache License, Version 2.0. The license and the artifact's provenance are packaged as
`META-INF/licenses/orthlib-storage/LICENSE.txt` and `NOTICE.txt`.

Its zstd encoder (`dev.orthlib.storage.zstd`), which writes codec 2 records, ports algorithms from
[Zstandard](https://github.com/facebook/zstd) (libzstd) 1.6.0, which is dual-licensed BSD or GPLv2; OrthLib takes it
under the BSD licence, as its own NOTICE says. Those parts remain under Zstandard's BSD licence, whose full text is in
`META-INF/licenses/orthlib-storage/NOTICE.txt`. No Zstandard native code is shipped.

## io.github.opencubicchunks.cubicchunks.core.lighting.phosphor package

MIT License

Copyright (c) 2018 @PhiPro95 and @Mathe172
Copyright (c) 2021 @jellysquid_
Copyright (c) 2021 OpenCubicChunks
Copyright (c) 2021 contributors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

## Everything else

MIT License

Copyright (c) 2021 OpenCubicChunks
Copyright (c) 2021 contributors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
