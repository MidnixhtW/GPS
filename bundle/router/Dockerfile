# Router: Valhalla's HTTP service from the pinned pyvalhalla wheel.
FROM python:3.12.16-slim-bookworm
RUN pip install --no-cache-dir pyvalhalla==3.9.3 \
    && useradd --system --no-create-home --uid 10002 router
COPY entrypoint.sh /usr/local/bin/router-entrypoint
RUN chmod 0755 /usr/local/bin/router-entrypoint
USER router
EXPOSE 8002
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s \
    CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8002/status', timeout=4)"
ENTRYPOINT ["/usr/local/bin/router-entrypoint"]
