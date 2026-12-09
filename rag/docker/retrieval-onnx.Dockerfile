# Retrieval-only image (Plan A): no torch, no transformers model loading — ONNX Runtime + INT8 BGE.
# Memory budget on a small box: Qdrant ~300M + this container ~250M + system ≈ 0.75G.
ARG BASE=python:3.12-slim
FROM ${BASE}

WORKDIR /app
ENV PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    HF_HUB_OFFLINE=1 \
    TRANSFORMERS_OFFLINE=1 \
    TOKENIZERS_PARALLELISM=false \
    OMP_NUM_THREADS=2 \
    RAG_EMBED_PROVIDER=onnx \
    RAG_EMBED_ONNX_PATH=/app/data/models/bge

COPY rag/requirements-retrieval.txt /app/rag/requirements-retrieval.txt
RUN pip install -r /app/rag/requirements-retrieval.txt

COPY rag /app/rag
ENV PYTHONPATH=/app

EXPOSE 8100
# 2 workers = 2x model RSS; keep 1 worker and rely on ONNX intra-op threads.
CMD ["uvicorn", "rag.retrieval.app:app", "--host", "0.0.0.0", "--port", "8100", "--workers", "1"]