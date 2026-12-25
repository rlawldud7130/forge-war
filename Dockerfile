FROM python:3.12-slim-bookworm
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 PIP_DISABLE_PIP_VERSION_CHECK=1
WORKDIR /app
COPY requirements.txt .
COPY wheels/ /wheels/
RUN if ls /wheels/*.whl >/dev/null 2>&1; then pip install --no-cache-dir --no-index --find-links=/wheels -r requirements.txt; else pip install --no-cache-dir -r requirements.txt; fi \
 && mkdir -p /data && chown 12001:12001 /data
COPY server/ server/
COPY web/ web/
USER 12001:12001
CMD ["python", "-m", "server.boot"]
