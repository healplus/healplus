FROM python:3.12-slim
RUN pip install --no-cache-dir --index-url https://download.pytorch.org/whl/cpu torch==2.11.0+cpu && pip install --no-cache-dir numpy pillow opencv-python-headless
USER 65534
CMD ["python","-B","/srv/inference.py"]
