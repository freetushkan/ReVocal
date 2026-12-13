# AI source-separation model

ReVocal integrates the Sherpa-ONNX runtime and downloads the UVR-MDX-NET
`UVR-MDX-NET-Voc_FT.onnx` model on demand.

- Runtime project: https://github.com/k2-fsa/sherpa-onnx
- Runtime base release: v2.0.3
- Runtime source revision: 850ce66123f8a769107c697d375b3b255e0c1371 (upstream source-separation progress callback change)
- ONNX Runtime: 1.28.2
- Model repository: https://huggingface.co/k2-fsa/sherpa-onnx-models
- Pinned model revision: 17675a4a2ff249e3ff98554623ac3dd8939565e8
- Fallback model source: https://github.com/k2-fsa/sherpa-onnx/releases/tag/source-separation-models
- Model file: UVR-MDX-NET-Voc_FT.onnx
- Model size: 66,762,795 bytes
- Model SHA-256: e411182ce2c53541fefdcc99a8f46f2fe03978eb22038b9497c1d9d95a00fad4

The model is downloaded on first AI use and is not checked into this Git
repository or bundled in the APK. The app verifies the exact file size and
SHA-256 digest before loading it. Downloads use Android's system Download
Manager and are stored in app-private storage after verification.

The Android runtime prefers ONNX Runtime's NNAPI execution provider so
compatible model operators can use device acceleration. The pinned Android
ONNX Runtime 1.28.2 build includes NNAPI. If the UVR model session cannot be
created with NNAPI, ReVocal retries initialization with the standard CPU
provider. The upstream source revision adds a progress callback after each
internal UVR window. ReVocal's Android build also applies a small source patch
so a non-zero callback result stops between windows when the user cancels.
This improves progress reporting and cancellation responsiveness; it does not
change model weights or by itself guarantee faster inference. AI inference is
local; audio is not uploaded to a server. During inference ReVocal holds a
partial CPU wake lock so processing can continue with the display off.

Both synchronized outputs (music/accompaniment and vocals) are encoded
separately as AAC at 256 kbit/s in M4A containers and kept in the app's
no-backup private storage across launches. The model weights are a separate
66.8 MB file cached by exact size and SHA-256; changing the Sherpa runtime does
not require downloading the model again. The large uncompressed PCM WAV files
are temporary and deleted after encoding. AI playback uses two synchronized
players with shared seeking, pitch and periodic drift correction. Independent
music and vocal sliders control both playback and the final mix. Save and Share
export one mixed M4A using the selected gains. The quality/speed slider changes
only the overlap between processing windows (2.0 to 0.75 seconds); the UVR
model's own 15-second window and input sample rate are unchanged. Lower overlap
reduces repeated inference at boundaries but may make transitions more audible.
Progress is reported by the model's internal window callback and the remaining
time estimate is smoothed from observed processing speed. Users can cancel
between UVR windows. The original audio file is never modified. Incomplete
temporary files are discarded on retry.

The normal 64-bit profile prefers the NNAPI execution provider and uses up to
four inference threads with 60-second app-level windows. If the NNAPI session
cannot be created, the native runtime retries with CPU. ARMv7 remains CPU-only,
with at most two threads and 20-second windows. Devices with 2 GiB of physical
RAM or less, and devices reported by Android as low-RAM, use a restricted
profile with one inference thread and 20-second windows. Other devices use the
same restricted settings only when Android reports critical memory pressure.
A reduction in currently available RAM alone does not disable NNAPI on a
64-bit device. Actual speed still depends on the chipset, thermal state, runtime
and model execution provider; no fixed processing time is guaranteed.

The UVR project README identifies Anjok07 and aufr33 as its core developers
and asks third-party applications using its models to credit UVR and its
developers. Model weights are a separate third-party asset; consult the
upstream UVR project and model provenance for applicable model terms.

For Android, the build workflow compiles the Sherpa-ONNX C API from pinned
upstream revision 850ce66123f8a769107c697d375b3b255e0c1371, based on v2.0.3,
and its ONNX Runtime 1.28.2 dependency for arm64-v8a and armeabi-v7a. NNAPI
is enabled from Android API 27. The app itself still installs on API 26, but
AI separation reports an explicit unsupported-OS message there; other app
features remain available. AI mode supports ARM64 and ARMv7 devices with NEON
running Android 8.1 (API 27) or later. On ARMv7, the app-level processing window
defaults to 20 seconds (30 seconds maximum). On both architectures, intra-op
threads start at the processor count reported by Android, then drop to half under
moderate RAM pressure or to one when Android reports critical memory pressure.

The Sherpa-ONNX runtime is distributed under Apache-2.0. Model weights remain
a separate asset with their own provenance and applicable terms.
