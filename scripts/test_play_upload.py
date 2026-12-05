#!/usr/bin/env python3
"""Tests for play_upload.py's release notes, store listings and track release."""

import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import play_upload  # noqa: E402


class ReleaseNotesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def changelog(self, locale, code, text):
        path = self.root / locale / 'changelogs' / f'{code}.txt'
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding='utf-8')

    def write(self, rel, text='x'):
        path = self.root / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding='utf-8')
        return path

    def test_maps_locales_and_trims(self):
        self.changelog('en-US', 386, '• Fixed things.\n')
        self.changelog('de', 386, '• Dinge repariert.\n')
        self.changelog('de', 385, 'old')
        self.assertEqual(play_upload.release_notes(self.root, 386), [
            {'language': 'de-DE', 'text': '• Dinge repariert.'},
            {'language': 'en-US', 'text': '• Fixed things.'},
        ])

    def test_missing_changelog_gives_no_notes(self):
        self.changelog('en-US', 385, 'x')
        self.assertEqual(play_upload.release_notes(self.root, 386), [])

    def test_rejects_notes_over_limit(self):
        self.changelog('en-US', 386, 'x' * (play_upload.NOTES_LIMIT + 1))
        with self.assertRaises(ValueError):
            play_upload.release_notes(self.root, 386)

    def test_repository_changelogs_fit(self):
        metadata = Path(__file__).resolve().parent.parent / 'fastlane' / 'metadata' / 'android'
        for changelog in metadata.glob('*/changelogs/*.txt'):
            with self.subTest(changelog=changelog):
                self.assertLessEqual(len(changelog.read_text(encoding='utf-8').strip()), play_upload.NOTES_LIMIT)

    def test_store_listings_maps_locales_and_checks_limits(self):
        self.write('en-US/title.txt', 'Nightjar\n')
        self.write('en-US/short_description.txt', 'Short text\n')
        self.write('en-US/full_description.txt', 'Full text\n')
        self.write('de/title.txt', 'Nightjar\n')
        self.write('de/full_description.txt', 'Volltext\n')
        self.assertEqual(play_upload.store_listings(self.root), [
            {'language': 'de-DE', 'title': 'Nightjar', 'fullDescription': 'Volltext'},
            {'language': 'en-US', 'title': 'Nightjar', 'shortDescription': 'Short text', 'fullDescription': 'Full text'},
        ])

    def test_rejects_description_over_limit(self):
        self.write('en-US/full_description.txt', 'x' * (play_upload.FULL_DESC_LIMIT + 1))
        with self.assertRaises(ValueError):
            play_upload.store_listings(self.root)

    def test_store_images_collects_graphics_and_sorted_screenshots(self):
        self.write('en-US/images/featureGraphic.png')
        self.write('en-US/images/tvBanner.png')
        self.write('en-US/images/phoneScreenshots/2_second.png')
        self.write('en-US/images/phoneScreenshots/1_first.png')
        self.write('en-US/images/phoneScreenshots/notes.txt')
        self.assertEqual(
            [(lang, kind, [p.name for p in paths]) for lang, kind, paths in play_upload.store_images(self.root)],
            [
                ('en-US', 'featureGraphic', ['featureGraphic.png']),
                ('en-US', 'tvBanner', ['tvBanner.png']),
                ('en-US', 'phoneScreenshots', ['1_first.png', '2_second.png']),
            ],
        )

    def test_ten_inch_screenshots_fall_back_to_seven_inch_unless_overridden(self):
        self.write('en-US/images/sevenInchScreenshots/1_home.png')
        self.write('en-US/images/sevenInchScreenshots/2_game.png')
        self.assertEqual(
            [(lang, kind, [p.name for p in paths]) for lang, kind, paths in play_upload.store_images(self.root)],
            [
                ('en-US', 'sevenInchScreenshots', ['1_home.png', '2_game.png']),
                ('en-US', 'tenInchScreenshots', ['1_home.png', '2_game.png']),
            ],
        )
        self.write('en-US/images/tenInchScreenshots/1_large.png')
        self.assertEqual(
            [(lang, kind, [p.name for p in paths]) for lang, kind, paths in play_upload.store_images(self.root)],
            [
                ('en-US', 'sevenInchScreenshots', ['1_home.png', '2_game.png']),
                ('en-US', 'tenInchScreenshots', ['1_large.png']),
            ],
        )

    def test_repository_store_listings_and_images_valid(self):
        metadata = Path(__file__).resolve().parent.parent / 'fastlane' / 'metadata' / 'android'
        listings = play_upload.store_listings(metadata)
        self.assertEqual({item['language'] for item in listings}, {'en-US', 'de-DE'})
        images = dict((kind, paths) for _, kind, paths in play_upload.store_images(metadata))
        self.assertIn('featureGraphic', images)
        self.assertIn('tvBanner', images)
        self.assertGreaterEqual(len(images['phoneScreenshots']), 2)
        self.assertGreaterEqual(len(images['sevenInchScreenshots']), 2)
        self.assertGreaterEqual(len(images['tenInchScreenshots']), 2)
        self.assertGreaterEqual(len(images['tvScreenshots']), 2)

    def test_track_release(self):
        self.assertEqual(play_upload.track_release(386, '4.12.9', 'completed', []),
                         {'name': '4.12.9', 'versionCodes': ['386'], 'status': 'completed'})
        notes = [{'language': 'en-US', 'text': 'x'}]
        self.assertEqual(play_upload.track_release(386, '4.12.9', 'draft', notes)['releaseNotes'], notes)


if __name__ == '__main__':
    unittest.main()
