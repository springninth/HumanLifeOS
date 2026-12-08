"""Pinned local ONNX embedding provider over a newline-delimited JSON stream.

The process reads requests from stdin and writes only protocol responses to
stdout. It never downloads a model and never persists request text.
"""
import argparse
import hashlib
import json
import os
import sys
from pathlib import Path

MODEL_NAME = "Xenova/bge-small-zh-v1.5"
MODEL_COMMIT = "75c43b069aac4d136ba6bc1122f995fedcfd2781"
MODEL_SHA256 = "15b717c382bcb518ba457b93ea6850ede7f4f1cd8937454aa06972366cd19bcc"
MODEL_BYTES = 24_010_842
TOKENIZER_SHA256 = "48cea5d44424912a6fd1ea647bf4fe50b55ab8b1e5879c3275f80e339e8fae26"
TOKENIZER_BYTES = 439_125
DIMENSION = 512
MAX_TOKENS = 512
MAX_BATCH = 8
QUERY_PREFIX = "为这个句子生成表示以用于检索相关文章："
FINGERPRINT = ":".join(("bge-small-zh-v1.5", MODEL_COMMIT, MODEL_SHA256,
                        TOKENIZER_SHA256, "query-prefix-v1", "cls-l2-v1"))


def _sha256_file(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


class ProviderFailure(Exception):
    def __init__(self, code, message):
        super().__init__(message)
        self.code = code


class LocalProvider:
    def __init__(self, model_dir):
        self.model_dir = Path(model_dir).expanduser().resolve()
        self.model_path = self.model_dir / "onnx" / "model_quantized.onnx"
        self.tokenizer_path = self.model_dir / "tokenizer.json"
        self._tokenizer = None
        self._session = None

    def load(self):
        if self._session is not None:
            return
        if not self.model_path.is_file() or not self.tokenizer_path.is_file():
            raise ProviderFailure("MODEL_UNAVAILABLE", "Pinned ONNX model or tokenizer is missing")
        try:
            if self.model_path.stat().st_size != MODEL_BYTES:
                raise ProviderFailure("MODEL_UNAVAILABLE", "Pinned ONNX model size does not match")
            if _sha256_file(self.model_path) != MODEL_SHA256:
                raise ProviderFailure("MODEL_UNAVAILABLE", "Pinned ONNX model SHA-256 does not match")
            if self.tokenizer_path.stat().st_size != TOKENIZER_BYTES:
                raise ProviderFailure("MODEL_UNAVAILABLE", "Pinned tokenizer size does not match")
            if _sha256_file(self.tokenizer_path) != TOKENIZER_SHA256:
                raise ProviderFailure("MODEL_UNAVAILABLE", "Pinned tokenizer SHA-256 does not match")
            from tokenizers import Tokenizer
            import onnxruntime as ort

            tokenizer = Tokenizer.from_file(str(self.tokenizer_path))
            tokenizer.no_truncation()
            tokenizer.no_padding()
            try:
                threads = int(os.environ.get("LIFEOS_EMBEDDING_THREADS", "2"))
            except ValueError:
                raise ProviderFailure("INVALID_CONFIGURATION", "LIFEOS_EMBEDDING_THREADS must be an integer") from None
            if not 1 <= threads <= 16:
                raise ProviderFailure("INVALID_CONFIGURATION", "LIFEOS_EMBEDDING_THREADS must be between 1 and 16")
            options = ort.SessionOptions()
            options.intra_op_num_threads = threads
            session = ort.InferenceSession(str(self.model_path), sess_options=options,
                                           providers=["CPUExecutionProvider"])
            input_names = {item.name for item in session.get_inputs()}
            if "input_ids" not in input_names or "attention_mask" not in input_names:
                raise ProviderFailure("MODEL_UNAVAILABLE", "ONNX model has unsupported inputs")
            output_names = [item.name for item in session.get_outputs()]
            if not output_names:
                raise ProviderFailure("MODEL_UNAVAILABLE", "ONNX model has no outputs")
            self._tokenizer = tokenizer
            self._session = session
            self._input_names = input_names
            self._output_name = output_names[0]
        except ProviderFailure:
            raise
        except Exception as error:
            raise ProviderFailure("MODEL_UNAVAILABLE", f"Could not load local model or dependencies: {error}") from None

    def status(self, identity):
        self.load()
        return {"id": identity, "available": True, "dimension": DIMENSION,
                "fingerprint": FINGERPRINT, "max_tokens": MAX_TOKENS, "model": MODEL_NAME}

    def embed(self, identity, mode, texts):
        if mode not in ("query", "document"):
            raise ProviderFailure("INVALID_REQUEST", "mode must be query or document")
        if not isinstance(texts, list) or not texts or len(texts) > MAX_BATCH:
            raise ProviderFailure("INVALID_REQUEST", f"texts must contain 1 to {MAX_BATCH} strings")
        if any(not isinstance(text, str) for text in texts):
            raise ProviderFailure("INVALID_REQUEST", "each texts item must be a string")
        self.load()
        try:
            import numpy as np

            encodings = []
            for text in texts:
                source = QUERY_PREFIX + text if mode == "query" else text
                encoded = self._tokenizer.encode(source, add_special_tokens=True)
                if len(encoded.ids) > MAX_TOKENS:
                    raise ProviderFailure("INPUT_LIMIT", f"input exceeds {MAX_TOKENS} tokens")
                encodings.append(encoded)
            pad_id = self._tokenizer.token_to_id("[PAD]")
            if pad_id is None:
                pad_id = 0
            width = max(len(item.ids) for item in encodings)
            ids = np.full((len(encodings), width), pad_id, dtype=np.int64)
            masks = np.zeros((len(encodings), width), dtype=np.int64)
            type_ids = np.zeros((len(encodings), width), dtype=np.int64)
            for index, item in enumerate(encodings):
                length = len(item.ids)
                ids[index, :length] = item.ids
                masks[index, :length] = item.attention_mask
                type_ids[index, :length] = item.type_ids
            feeds = {"input_ids": ids, "attention_mask": masks}
            if "token_type_ids" in self._input_names:
                feeds["token_type_ids"] = type_ids
            output = self._session.run([self._output_name], feeds)[0]
            vectors = np.asarray(output)[:, 0, :].astype(np.float32)
            if vectors.shape[1] != DIMENSION:
                raise ProviderFailure("MODEL_UNAVAILABLE", "ONNX output dimension is not 512")
            norms = np.linalg.norm(vectors, axis=1, keepdims=True)
            if not np.isfinite(vectors).all() or not np.isfinite(norms).all() or (norms <= 0).any():
                raise ProviderFailure("INFERENCE_FAILED", "ONNX output contains invalid values")
            vectors = vectors / norms
            return {"id": identity, "vectors": vectors.tolist(), "dimension": DIMENSION,
                    "fingerprint": FINGERPRINT}
        except ProviderFailure:
            raise
        except Exception as error:
            raise ProviderFailure("INFERENCE_FAILED", f"Local embedding failed: {error}") from None


def _response(provider, request):
    if not isinstance(request, dict):
        raise ProviderFailure("INVALID_REQUEST", "request must be a JSON object")
    identity = request.get("id")
    if not isinstance(identity, str) or not identity:
        raise ProviderFailure("INVALID_REQUEST", "id must be a non-empty string")
    if request.get("op") == "status":
        return provider.status(identity)
    return provider.embed(identity, request.get("mode"), request.get("texts"))


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model-dir", required=True, help="Local pinned model directory; no network access is used")
    args = parser.parse_args(argv)
    if not Path(args.model_dir).is_absolute():
        parser.error("--model-dir must be an absolute path")
    provider = LocalProvider(args.model_dir)
    sys.stdin.reconfigure(encoding="utf-8")
    sys.stdout.reconfigure(encoding="utf-8")
    for line in sys.stdin:
        request = None
        try:
            request = json.loads(line)
            response = _response(provider, request)
        except json.JSONDecodeError:
            response = {"id": None, "error": {"code": "INVALID_JSON", "message": "Request line is not valid JSON"}}
        except ProviderFailure as error:
            identity = request.get("id") if isinstance(request, dict) else None
            response = {"id": identity, "error": {"code": error.code, "message": str(error)}}
        except Exception as error:  # keep a malformed frame from killing the persistent worker
            identity = request.get("id") if isinstance(request, dict) else None
            response = {"id": identity, "error": {"code": "PROVIDER_ERROR", "message": str(error)}}
        try:
            print(json.dumps(response, ensure_ascii=False, allow_nan=False), flush=True)
        except (TypeError, ValueError):
            print(json.dumps({"id": None, "error": {"code": "PROVIDER_ERROR", "message": "Response is not valid JSON"}}), flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
