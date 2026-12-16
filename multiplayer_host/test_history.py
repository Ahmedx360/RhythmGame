import tempfile
import unittest
from pathlib import Path

from history import HistoryStore


class HistoryStoreTests(unittest.TestCase):
    def test_records_and_reads_ranked_match(self):
        with tempfile.TemporaryDirectory() as directory:
            store = HistoryStore(Path(directory) / "history.sqlite3")
            results = [
                {"player_name": "Host", "score": 2000, "accuracy": 99.5,
                 "max_combo": 40, "grade": "S"},
                {"player_name": "Guest", "score": 1800, "accuracy": 98.0,
                 "max_combo": 35, "grade": "A"},
            ]
            match_id = store.record_match(
                "123456", "Test Song", "HARD", "round-1", results
            )
            matches = store.recent_matches()
            self.assertEqual(1, match_id)
            self.assertEqual(1, len(matches))
            self.assertEqual("Test Song", matches[0]["song_title"])
            self.assertEqual(results, matches[0]["results"])


if __name__ == "__main__":
    unittest.main()
