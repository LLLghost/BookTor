"""Make the small offline selection from a verified Booktor Open Library snapshot."""
import gzip
import json
import re
import sys
import unicodedata
from collections import defaultdict


def key(text):
    text = unicodedata.normalize("NFKC", text).lower().replace("ё", "е")
    return " ".join(re.findall(r"[^\W_]+", text))


def entries(path):
    with gzip.open(path, "rt", encoding="utf-8") as data:
        header = json.loads(next(data))
        if header["booktorOpenLibraryRatings"] != 1:
            raise ValueError("Unexpected snapshot format")
        yield header["snapshot"]
        for line in data:
            yield json.loads(line)


def selection(path):
    # Keep the APK small. The full snapshot remains a separate download.
    data = entries(path)
    yield [next(data)]
    selected = defaultdict(list)
    for work, total, votes, titles, authors in data:
        if votes < 2 or work == "OL4515941W":  # Advertisement in the source snapshot
            continue
        for title in titles:
            for author in authors:
                if (votes >= 100 and author == authors[0]) or (re.search("[А-Яа-яЁё]", title) and re.search("[А-Яа-яЁё]", author)):
                    pair = key(title), " ".join(sorted(key(author).split()))
                    if all(pair):
                        selected[pair].append([work, total, votes, title, author])
    # A title/author pair must still be unique when considering the omitted works.
    wanted = {t for t, _ in selected}
    data = entries(path)
    next(data)
    for work, _, _, titles, authors in data:
        for title in titles:
            t = key(title)
            if t not in wanted:
                continue
            for author in authors:
                pair = t, " ".join(sorted(key(author).split()))
                if pair in selected and selected[pair][0][0] != work:
                    del selected[pair]
    for pair in sorted(selected):
        yield selected[pair][0]


if __name__ == "__main__":
    for row in selection(sys.argv[1]):
        print(json.dumps(row, ensure_ascii=False, separators=(",", ":")))
