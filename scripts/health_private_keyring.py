"""Headless keyring with private key and authenticated encrypted credential file."""
import base64
import fcntl
import json
import os
from pathlib import Path
import tempfile
from contextlib import contextmanager
from Crypto.Cipher import AES
from keyring.backend import KeyringBackend
from keyring.errors import PasswordDeleteError


class PrivateKeyring(KeyringBackend):
    priority = 1

    def __init__(self, directory):
        self.directory = Path(directory)
        self.directory.mkdir(mode=0o700, parents=True, exist_ok=True)
        if self.directory.stat().st_mode & 0o077:
            raise RuntimeError("Health credential directory must be private")

    @contextmanager
    def locked(self):
        fd = os.open(self.directory / 'lock', os.O_CREAT | os.O_RDWR, 0o600)
        try:
            fcntl.flock(fd, fcntl.LOCK_EX)
            yield
        finally:
            os.close(fd)

    def key(self):
        path = self.directory / 'key'
        try:
            fd = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        except FileExistsError:
            pass
        else:
            with os.fdopen(fd, 'wb') as f:
                f.write(os.urandom(32))
        if path.stat().st_mode & 0o077:
            raise RuntimeError('Health credential key must be private')
        return path.read_bytes()

    def read(self):
        path = self.directory / 'credentials'
        if not path.exists():
            return {}
        if path.stat().st_mode & 0o077:
            raise RuntimeError('Health credential file must be private')
        raw = path.read_bytes()
        cipher = AES.new(self.key(), AES.MODE_GCM, nonce=raw[:16])
        return json.loads(cipher.decrypt_and_verify(raw[32:], raw[16:32]))

    def write(self, data):
        cipher = AES.new(self.key(), AES.MODE_GCM)
        encrypted, tag = cipher.encrypt_and_digest(json.dumps(data).encode())
        fd, name = tempfile.mkstemp(dir=self.directory)
        try:
            with os.fdopen(fd, 'wb') as f:
                f.write(cipher.nonce + tag + encrypted)
            os.replace(name, self.directory / 'credentials')
        finally:
            if os.path.exists(name):
                os.unlink(name)

    def get_password(self, service, username):
        with self.locked():
            return self.read().get(json.dumps([service, username]))

    def set_password(self, service, username, password):
        with self.locked():
            data = self.read()
            data[json.dumps([service, username])] = password
            self.write(data)

    def delete_password(self, service, username):
        with self.locked():
            data = self.read()
            key = json.dumps([service, username])
            if key not in data:
                raise PasswordDeleteError('Credential not found')
            del data[key]
            self.write(data)
