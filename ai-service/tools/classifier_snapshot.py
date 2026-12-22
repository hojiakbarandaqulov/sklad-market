"""Build the read-only, deterministic seller lookup snapshot. No server-side file uploads."""
import gzip
import re
import sys
from pathlib import Path

import openpyxl
import xlrd


def clean(value):
    return " ".join(str(value or "").split())


def rows(enkt, stat):
    sheet = xlrd.open_workbook(enkt).sheet_by_index(0)
    assert sheet.row_values(0)[:2] == ["Код", "Наименование товара и услуг"]
    seen = set()
    for index in range(1, sheet.nrows):
        code, name = map(clean, sheet.row_values(index)[:2])
        if not re.fullmatch(r"\d\d\.\d\d\.\d\d\.\d{3}-\d{5}", code) or not name or code in seen:
            raise ValueError(f"Invalid ENKT at row {index + 1}")
        seen.add(code)
        yield code, name, "", "", "", ""

    # D is an 11-digit subposition, never a complete 17-digit invoice code.
    sheet = openpyxl.load_workbook(stat, read_only=True, data_only=True).active
    links = set()
    for row in sheet.iter_rows(min_row=5, values_only=True):
        prefix, uz, ru = map(clean, row[3:6])
        code, label_uz, label_ru = map(clean, row[9:12])
        if re.fullmatch(r"\d{7}", code) and re.fullmatch(r"\d{11}", prefix) and label_ru:
            links.add((f"{code[:2]}.{code[2:4]}.{code[4:6]}.{code[6]}", label_ru, label_uz, prefix, ru, uz))
    if not links:
        raise ValueError("No valid SKP rows")
    yield from sorted(links)


if __name__ == "__main__":
    data = list(rows(*sys.argv[1:]))
    out = Path(__file__).resolve().parents[1] / "src/main/resources/seller-codes.tsv.gz"
    out.write_bytes(gzip.compress("".join("\t".join(r) + "\n" for r in data).encode(), mtime=0))
    print(len(data), "rows,", out.stat().st_size, "bytes")
