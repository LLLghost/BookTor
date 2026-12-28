import gzip
import json
import tempfile
import unittest
from pathlib import Path

from build_starter_ratings import selection


class StarterRatingsTest(unittest.TestCase):
    def test_selects_unique_works_across_the_entire_snapshot(self):
        rows = [
            {"booktorOpenLibraryRatings": 1, "snapshot": "2026-11-30"},
            ["OL1W", 17, 4, ["Парящий лёд"], ["Мира Лунная"]],
            ["OL2W", 5, 1, ["Парящий лед"], ["Лунная Мира"]],
            ["OL3W", 8, 2, ["Сад огней"], ["Иван Горный"]],
            ["OL4W", 397, 100, ["Rainy Stars"], ["Moon Tree", "Tree Moon"]],
            ["OL5W", 7, 2, ["Quiet Sea"], ["Moon Tree"]],
        ]
        with tempfile.TemporaryDirectory() as folder:
            snapshot = Path(folder) / "ratings.gz"
            with gzip.open(snapshot, "wt", encoding="utf-8") as out:
                for row in rows:
                    print(json.dumps(row), file=out)
            result = list(selection(snapshot))
            self.assertEqual(["2026-11-30"], result[0])
            self.assertEqual({"OL3W", "OL4W"}, {row[0] for row in result[1:]})
            self.assertEqual(3, len(result))
