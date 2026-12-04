
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED

BASE_DIR = Path(__file__).resolve().parent

folders = {
    "backend/src": "b_src.zip",
    "frontend/src": "f_src.zip",
}

for folder, zip_name in folders.items():
    source = BASE_DIR / folder
    output = BASE_DIR / zip_name

    if not source.is_dir():
        print(f"Skipping: {source} not found")
        continue

    with ZipFile(output, "w", ZIP_DEFLATED) as zip_file:
        for file in source.rglob("*"):
            if file.is_file():
                zip_file.write(
                    file,
                    arcname=Path("src") / file.relative_to(source)
                )

    print(f"Created: {output.name}")
