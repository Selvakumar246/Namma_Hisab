FROM python:3.11-slim

WORKDIR /app

COPY backend/requirements.txt .
RUN pip install --no-cache-dir --upgrade pip \
    && pip install --no-cache-dir --retries 15 --timeout 120 aiohttp python-dotenv \
    && pip install --no-cache-dir --retries 15 --timeout 120 -r requirements.txt

COPY backend/ ./backend/
COPY assets/images/nammahisab_logo.png ./assets/images/nammahisab_logo.png

ENV PYTHONUNBUFFERED=1
ENV PORT=8000

EXPOSE 8000

CMD ["python", "backend/server.py"]
