"""Install the pinned tokenizer referenced in the official DeepSeek token-usage docs."""

from hashlib import sha256
from io import BytesIO
from pathlib import Path
from urllib.request import urlopen
from zipfile import ZipFile

URL = "https://cdn.deepseek.com/api-docs/deepseek_v4_tokenizer.zip"
SHA256 = "e7310d1dafe0a86d8a5629fe78a7c763760f651db9b8682718a1781dcd6fe495"

with urlopen(URL, timeout=30) as response:
    archive = response.read()
if sha256(archive).hexdigest() != SHA256:
    raise SystemExit("DeepSeek tokenizer archive checksum mismatch")
with ZipFile(BytesIO(archive)) as archive:
    Path("tokenizer.json").write_bytes(archive.read("deepseek_v4_tokenizer/tokenizer.json"))
