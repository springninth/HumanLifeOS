import os
import tempfile
import unittest
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path
from keyring.errors import PasswordDeleteError
from health_private_keyring import PrivateKeyring


def write_item(args):
    directory, index = args
    PrivateKeyring(directory).set_password('service', str(index), 'value' + str(index))


class PrivateKeyringTest(unittest.TestCase):
    def test_storage_permissions_concurrency_and_tamper(self):
        with tempfile.TemporaryDirectory() as directory:
            ring = PrivateKeyring(directory)
            ring.set_password('service', 'user', 'secret-value')
            self.assertEqual(ring.get_password('service', 'user'), 'secret-value')
            path = Path(directory) / 'credentials'
            self.assertNotIn(b'secret-value', path.read_bytes())
            for name in ('key', 'credentials', 'lock'):
                self.assertEqual(os.stat(Path(directory) / name).st_mode & 0o077, 0)
            with ProcessPoolExecutor(max_workers=4) as pool:
                list(pool.map(write_item, [(directory, i) for i in range(12)]))
            for i in range(12):
                self.assertEqual(ring.get_password('service', str(i)), 'value' + str(i))
            ring.delete_password('service', 'user')
            self.assertIsNone(ring.get_password('service', 'user'))
            with self.assertRaises(PasswordDeleteError):
                ring.delete_password('service', 'user')
            data = bytearray(path.read_bytes())
            data[-1] ^= 1
            path.write_bytes(data)
            with self.assertRaises(ValueError):
                ring.get_password('service', '0')

if __name__ == '__main__':
    unittest.main()
