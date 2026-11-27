FROM python:3.12-slim AS build
RUN apt-get update && apt-get install -y --no-install-recommends clang git ca-certificates && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY ops/lua-preview /app/ops/lua-preview
RUN python ops/lua-preview/build.py

FROM python:3.12-slim
RUN pip install --no-cache-dir Pillow==11.3.0
WORKDIR /app
COPY --from=build /app/target/lua-preview/build/lua-preview /app/target/lua-preview/build/lua-preview
COPY ops/lua-preview/worker.py ops/lua-preview/profile.json /app/ops/lua-preview/
USER 65534:65534
ENTRYPOINT ["python", "-I", "/app/ops/lua-preview/worker.py"]
