# 思考层（Python）。只在内网被后端调用，不对外暴露端口。
FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1

WORKDIR /app

RUN apt-get update && apt-get install -y --no-install-recommends \
    libreoffice-writer libreoffice-impress fonts-noto-cjk \
    tesseract-ocr tesseract-ocr-eng tesseract-ocr-chi-sim \
    && rm -rf /var/lib/apt/lists/*

# 先装依赖：这一层可以被缓存，改代码不会重装
COPY agent-service/requirements.txt ./
RUN pip install --no-cache-dir -r requirements.txt

COPY agent-service/fetch_tokenizer.py ./
RUN python fetch_tokenizer.py

COPY agent-service/app ./app
# 共享契约（唯一真相）：Java 与 Python 都校验同一份 schema
COPY contracts /contracts

# 非 root 运行
RUN useradd -m -u 10001 agent && chown -R agent:agent /app
USER agent

EXPOSE 8001

# 健康检查用 Python 自带库，避免额外装 curl
HEALTHCHECK --interval=10s --timeout=3s --start-period=15s --retries=5 \
    CMD python -c "import urllib.request,sys; sys.exit(0 if urllib.request.urlopen('http://127.0.0.1:8001/v1/health', timeout=2).status == 200 else 1)"

CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8001"]
