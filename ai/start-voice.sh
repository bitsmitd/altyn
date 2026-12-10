#!/bin/sh
# Локальный сервер расшифровки голосовых сообщений. Работает без интернета.
# Нужны: whisper-cpp и ffmpeg (brew install whisper-cpp ffmpeg) и файл модели в папке models.
# Сайт находит его сам по адресу http://host.docker.internal:8178 (см. docker-compose.yml, STT_URL).
cd "$(dirname "$0")"
MODEL="${1:-models/ggml-small.bin}"
[ -f "$MODEL" ] || { echo "Нет файла модели $MODEL. Скачайте: https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.bin"; exit 1; }
exec whisper-server -m "$MODEL" -l ru --host 0.0.0.0 --port 8178 --convert
