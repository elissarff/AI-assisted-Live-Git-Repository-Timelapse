import importlib.util
import io
from pathlib import Path
import tarfile
import tempfile
import unittest

spec=importlib.util.spec_from_file_location('release',Path(__file__).with_name('release.py'))
release=importlib.util.module_from_spec(spec);spec.loader.exec_module(release)

class ReleaseSecurityTests(unittest.TestCase):
    def test_rejects_links_traversal_and_credentials(self):
        for name in ['../etc/shadow','/etc/shadow','frontend/.env','backend/other','frontend/../../etc/shadow']:
            with self.subTest(name=name),self.assertRaises(ValueError):
                release.validate_member(tarfile.TarInfo(name))
        link=tarfile.TarInfo('frontend/x');link.type=tarfile.SYMTYPE;link.linkname='/etc'
        with self.assertRaises(ValueError): release.validate_member(link)
        oversized=tarfile.TarInfo('frontend/large');oversized.size=release.MAX_SOURCE+1
        with self.assertRaises(ValueError):release.validate_member(oversized)

    def test_installer_does_not_follow_symlink_ancestors(self):
        with tempfile.TemporaryDirectory() as root:
            root=Path(root).resolve();real=root/'real';real.mkdir();(real/'secret').write_text('secret')
            (root/'link').symlink_to(real,target_is_directory=True)
            with self.assertRaises(OSError): release.install_file(root/'link/secret',root/'copied')
            self.assertFalse((root/'copied').exists())

    def test_duplicate_archive_entries_are_rejected(self):
        with tempfile.TemporaryDirectory() as root:
            root=Path(root).resolve();archive=root/'source.tar'
            with tarfile.open(archive,'w') as out:
                for _ in range(2):
                    member=tarfile.TarInfo('manifest.json');member.size=2
                    out.addfile(member,io.BytesIO(b'{}'))
            dest=root/'out';dest.mkdir()
            with self.assertRaises(ValueError): release.extract_source(archive,dest)

    def test_valid_regular_artifact_is_copied(self):
        with tempfile.TemporaryDirectory() as root:
            root=Path(root).resolve();(root/'input').write_bytes(b'jar')
            release.install_file(root/'input',root/'output')
            self.assertEqual((root/'output').read_bytes(),b'jar')

if __name__=='__main__':unittest.main()
