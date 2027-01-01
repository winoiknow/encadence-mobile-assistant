# Other people's work in this app

The app's own code is under Apache 2.0 ([LICENSE](LICENSE)). These files, which are part of the repository and of the APK, have their own terms:

| File in `app/src/main/assets/` | From | License |
|---|---|---|
| `wakeword/hey_jarvis_v0.1.onnx` | [openWakeWord](https://github.com/dscripka/openWakeWord) | [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/): **not for commercial use** |
| `wakeword/melspectrogram.onnx`, `wakeword/embedding_model.onnx` | [openWakeWord](https://github.com/dscripka/openWakeWord), the second one after a model by Google | openWakeWord lists all its models under CC BY-NC-SA 4.0, and Google's original under Apache 2.0 |
| `ocr/find.onnx`, `ocr/read.onnx`, `ocr/characters.txt` | PP-OCRv6 tiny by [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR): its [detection](https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_det_onnx) and [recognition](https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_rec_onnx) models | Apache 2.0 |
| `vad/silero_vad.onnx` | [Silero VAD](https://github.com/snakers4/silero-vad) | MIT |

To use the app commercially, replace the openWakeWord models or ask their author. You can import your own wake word in the app's settings,
but it still needs the two shared models.

The libraries the app is built with are listed in [`gradle/libs.versions.toml`](gradle/libs.versions.toml).
