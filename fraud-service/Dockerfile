FROM python:3.13.18-slim-trixie
ENV PYTHONUNBUFFERED=1
WORKDIR /service
COPY requirements.txt ./
# Only ready-made packages whose hash matches, so no compiler is needed. pip itself is not needed afterwards.
RUN pip install --no-cache-dir --only-binary :all: --require-hashes -r requirements.txt && pip uninstall -y pip
COPY app app
RUN useradd --system --no-create-home fraud
USER fraud
EXPOSE 8000
CMD ["python", "-m", "app.main"]
