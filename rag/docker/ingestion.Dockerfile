FROM python:3.12-slim

WORKDIR /app
ENV PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    HF_HUB_OFFLINE=1 \
    TRANSFORMERS_OFFLINE=1

COPY rag/requirements.txt /app/rag/requirements.txt
RUN pip install -r /app/rag/requirements.txt

COPY rag /app/rag
ENV PYTHONPATH=/app

EXPOSE 8101
CMD ["uvicorn", "rag.ingestion.app:app", "--host", "0.0.0.0", "--port", "8101"]
