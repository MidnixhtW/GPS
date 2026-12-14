# Setup builder: Valhalla build tools, pyosmium and the privatenav_setup stages.
FROM python:3.12.16-slim-bookworm
RUN pip install --no-cache-dir pyvalhalla==3.9.3 osmium==4.4.0
COPY pyproject.toml /src/pyproject.toml
COPY privatenav_setup /src/privatenav_setup
RUN pip install --no-cache-dir /src
ENTRYPOINT ["python", "-m", "privatenav_setup"]
