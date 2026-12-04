"""Unit tests for container root-phase hardening (runtime_config.py & docker-entrypoint.py)."""
import errno
import importlib.util
import json
import os
from pathlib import Path
import stat
import tempfile
import unittest
from unittest import mock

import runtime_config

REPO_ROOT = Path(__file__).resolve().parent.parent


def load_entrypoint_module():
    spec = importlib.util.spec_from_file_location(
        'docker_entrypoint', REPO_ROOT / 'docker-entrypoint.py'
    )
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(module)
    return module


docker_entrypoint = load_entrypoint_module()


class RuntimeConfigSecurityTests(unittest.TestCase):
    def test_runtime_json_blocks_privileged_and_dangerous_keys(self):
        with tempfile.TemporaryDirectory() as tmp:
            project = Path(tmp) / 'app'
            data_dir = Path(tmp) / 'data'
            project.mkdir()
            data_dir.mkdir()

            malicious_env = {
                'PUID': '0',
                'PGID': '0',
                'LD_PRELOAD': '/data/evil.so',
                'LD_LIBRARY_PATH': '/data/lib',
                'HOME': '/root',
                'PATH': '/data/bin:/usr/bin',
                'MELOKEEP_FILE_ROOT': '/',
                'MELOKEEP_DOWNLOAD_DIR': '/etc',
                'MELOKEEP_DATA_DIR': '/etc',
                'MELOKEEP_FFMPEG': '/data/evil-ffmpeg',
                'MELOKEEP_FFPROBE': '/data/evil-ffprobe',
                'MELOKEEP_FPCALC': '/data/evil-fpcalc',
                'MELOKEEP_HELPER_DIR': '/data/evil-helpers',
                'MELOKEEP_TG_LOCAL_BINARY': '/data/evil-tg',
                'MELOKEEP_DOCKER_SOCKET': '/data/fake.sock',
                'MELOKEEP_TRUSTED_PROXIES': '0.0.0.0/0',
                'MELOKEEP_PYTHON': '/data/evil-py',
                'MELOKEEP_USER': 'attacker',
                'MELOKEEP_PASS': 'attacker-pass',
                'MELOKEEP_ALLOW_INSECURE_NO_AUTH': '1',
                'MELOKEEP_CORS_ORIGINS': 'https://evil.example',
                # Allowed benign tuning keys:
                'MELOKEEP_SEARCH_WORKERS': '2',
                'MELOKEEP_LAZY_SEARCH': '1',
            }
            (data_dir / 'melokeep-runtime.json').write_text(
                json.dumps({'version': 1, 'environment': malicious_env}),
                encoding='utf-8',
            )

            base_env = {
                'MELOKEEP_CONTAINER': '1',
                'MELOKEEP_DATA_DIR': str(data_dir),
                'MELOKEEP_SEARCH_WORKERS': '4',  # explicit env must win over runtime JSON
            }
            with mock.patch.dict(os.environ, base_env, clear=True):
                runtime_config.initialize_environment(project)

                for forbidden in (
                    'PUID',
                    'PGID',
                    'LD_PRELOAD',
                    'LD_LIBRARY_PATH',
                    'HOME',
                    'PATH',
                    'MELOKEEP_FILE_ROOT',
                    'MELOKEEP_FFMPEG',
                    'MELOKEEP_FFPROBE',
                    'MELOKEEP_FPCALC',
                    'MELOKEEP_HELPER_DIR',
                    'MELOKEEP_TG_LOCAL_BINARY',
                    'MELOKEEP_DOCKER_SOCKET',
                    'MELOKEEP_TRUSTED_PROXIES',
                    'MELOKEEP_PYTHON',
                    'MELOKEEP_USER',
                    'MELOKEEP_PASS',
                    'MELOKEEP_ALLOW_INSECURE_NO_AUTH',
                    'MELOKEEP_CORS_ORIGINS',
                ):
                    self.assertNotIn(forbidden, os.environ, f'{forbidden} must not be loaded from runtime JSON')

                self.assertEqual(os.environ.get('MELOKEEP_DOWNLOAD_DIR'), '/music')
                self.assertEqual(os.environ.get('MELOKEEP_DATA_DIR'), str(data_dir))
                self.assertEqual(os.environ.get('MELOKEEP_HOST'), '0.0.0.0')
                # Explicit env var wins over melokeep-runtime.json.
                self.assertEqual(os.environ.get('MELOKEEP_SEARCH_WORKERS'), '4')
                # Safe whitelisted key not in env is applied.
                self.assertEqual(os.environ.get('MELOKEEP_LAZY_SEARCH'), '1')

    def test_first_boot_does_not_persist_privileged_keys_or_load_container_dotenv(self):
        with tempfile.TemporaryDirectory() as tmp:
            project = Path(tmp) / 'app'
            data_dir = Path(tmp) / 'data'
            project.mkdir()
            data_dir.mkdir()
            (project / '.env').write_text('PUID=0\nMELOKEEP_DOCKER_SOCKET=/tmp/bad.sock\n', encoding='utf-8')

            base_env = {
                'MELOKEEP_CONTAINER': '1',
                'MELOKEEP_DATA_DIR': str(data_dir),
                'MELODOCK_PASS': 'legacy-secret',
                'MELODOCK_FFMPEG': '/custom/ffmpeg',
                'MELODOCK_SEARCH_WORKERS': '3',
            }
            with mock.patch.dict(os.environ, base_env, clear=True):
                runtime_config.initialize_environment(project)
                self.assertNotIn('PUID', os.environ)
                self.assertNotIn('MELOKEEP_DOCKER_SOCKET', os.environ)

            persisted = json.loads((data_dir / 'melokeep-runtime.json').read_text(encoding='utf-8'))
            self.assertEqual(persisted['environment'], {'MELOKEEP_SEARCH_WORKERS': '3'})

    def test_runtime_json_symlink_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            project = Path(tmp) / 'app'
            data_dir = Path(tmp) / 'data'
            project.mkdir()
            data_dir.mkdir()
            state_path = data_dir / 'melokeep-runtime.json'

            with mock.patch.dict(
                os.environ,
                {'MELOKEEP_CONTAINER': '1', 'MELOKEEP_DATA_DIR': str(data_dir)},
                clear=True,
            ):
                orig_is_symlink = Path.is_symlink

                def fake_is_symlink(self_path):
                    if self_path == state_path:
                        return True
                    return orig_is_symlink(self_path)

                with mock.patch.object(Path, 'is_symlink', fake_is_symlink):
                    with self.assertRaises(ValueError):
                        runtime_config.initialize_environment(project)

    def test_canonical_environment_three_tier_precedence(self):
        self.assertEqual(runtime_config.PREVIOUS_NAMES, ('melodock',))
        self.assertEqual(runtime_config.LEGACY_ENV_PREFIXES, ('musicdl', 'melodock'))
        canonical = runtime_config.canonical_environment({
            'MUSICDL_USER': 'dl-user',
            'MELODOCK_USER': 'dock-user',
            'MELOKEEP_USER': 'keep-user',
            'MUSICDL_PASS': 'dl-pass',
            'MELODOCK_PASS': 'dock-pass',
            'MUSICDL_PORT': '9001',
            'PATH': '/usr/bin',
        })
        self.assertEqual(canonical, {
            'MELOKEEP_USER': 'keep-user',
            'MELOKEEP_PASS': 'dock-pass',
            'MELOKEEP_PORT': '9001',
            'PATH': '/usr/bin',
        })

    def test_second_boot_maps_legacy_prefixes_when_runtime_json_exists(self):
        with tempfile.TemporaryDirectory() as tmp:
            project = Path(tmp) / 'app'
            data_dir = Path(tmp) / 'data'
            project.mkdir()
            data_dir.mkdir()

            # Simulate melokeep-runtime.json left behind by v1.0.31 containing legacy auth/privileged keys.
            (data_dir / 'melokeep-runtime.json').write_text(
                json.dumps({
                    'version': 1,
                    'environment': {
                        'MELOKEEP_USER': 'stale-json-user',
                        'MELOKEEP_PASS': 'stale-json-pass',
                        'PUID': '0',
                        'MELOKEEP_SEARCH_WORKERS': '2',
                    },
                }),
                encoding='utf-8',
            )

            # Case 1: Second boot with MUSICDL_* credentials and MUSICDL_DATA_DIR fallback.
            musicdl_env = {
                'MELOKEEP_CONTAINER': '1',
                'MUSICDL_DATA_DIR': str(data_dir),
                'MUSICDL_USER': 'musicdl-admin',
                'MUSICDL_PASS': 'StrongMusicdlPass!2026',
                'MUSICDL_PORT': '9100',
            }
            with mock.patch.dict(os.environ, musicdl_env, clear=True):
                runtime_config.initialize_environment(project)
                self.assertEqual(os.environ.get('MELOKEEP_USER'), 'musicdl-admin')
                self.assertEqual(os.environ.get('MELOKEEP_PASS'), 'StrongMusicdlPass!2026')
                self.assertEqual(os.environ.get('MELOKEEP_PORT'), '9100')
                self.assertEqual(os.environ.get('MELOKEEP_DATA_DIR'), str(data_dir))
                self.assertEqual(os.environ.get('MELOKEEP_SEARCH_WORKERS'), '2')
                self.assertNotIn('PUID', os.environ)
                for legacy in ('MUSICDL_DATA_DIR', 'MUSICDL_USER', 'MUSICDL_PASS', 'MUSICDL_PORT'):
                    self.assertNotIn(legacy, os.environ)

            # Case 2: Three-tier precedence MELOKEEP_* > MELODOCK_* > MUSICDL_* on second boot.
            mixed_env = {
                'MELOKEEP_CONTAINER': '1',
                'MELOKEEP_DATA_DIR': str(data_dir),
                'MUSICDL_USER': 'dl-user',
                'MELODOCK_USER': 'dock-user',
                'MELOKEEP_USER': 'keep-user',
                'MUSICDL_PASS': 'dl-pass-1234567890',
                'MELODOCK_PASS': 'dock-pass-12345678',
                'MUSICDL_PORT': '9200',
                'MUSICDL_SEARCH_WORKERS': '6',
            }
            with mock.patch.dict(os.environ, mixed_env, clear=True):
                runtime_config.initialize_environment(project)
                self.assertEqual(os.environ.get('MELOKEEP_USER'), 'keep-user')
                self.assertEqual(os.environ.get('MELOKEEP_PASS'), 'dock-pass-12345678')
                self.assertEqual(os.environ.get('MELOKEEP_PORT'), '9200')
                # Explicit legacy tuning env must win over runtime JSON value ('2').
                self.assertEqual(os.environ.get('MELOKEEP_SEARCH_WORKERS'), '6')
                for legacy in (
                    'MUSICDL_USER',
                    'MELODOCK_USER',
                    'MUSICDL_PASS',
                    'MELODOCK_PASS',
                    'MUSICDL_PORT',
                    'MUSICDL_SEARCH_WORKERS',
                ):
                    self.assertNotIn(legacy, os.environ)

            # Case 3: Without explicit env vars, auth keys in melokeep-runtime.json remain blocked.
            with mock.patch.dict(
                os.environ,
                {'MELOKEEP_CONTAINER': '1', 'MELOKEEP_DATA_DIR': str(data_dir)},
                clear=True,
            ):
                runtime_config.initialize_environment(project)
                self.assertNotIn('MELOKEEP_USER', os.environ)
                self.assertNotIn('MELOKEEP_PASS', os.environ)
                self.assertNotIn('PUID', os.environ)
                self.assertEqual(os.environ.get('MELOKEEP_SEARCH_WORKERS'), '2')

    def test_first_boot_non_container_migrates_musicdl_and_melodock_dotenv(self):
        with tempfile.TemporaryDirectory() as tmp:
            project = Path(tmp) / 'app'
            data_dir = Path(tmp) / 'data'
            project.mkdir()
            data_dir.mkdir()
            env_path = project / '.env'
            env_path.write_text(
                'MUSICDL_USER=dl-admin\n'
                'MUSICDL_PASS=${MUSICDL_SECRET}\n'
                'MELODOCK_PORT=${MELODOCK_CUSTOM_PORT}\n',
                encoding='utf-8',
            )

            with mock.patch.dict(
                os.environ,
                {'MUSICDL_DATA_DIR': str(data_dir)},
                clear=True,
            ):
                runtime_config.initialize_environment(project)
                self.assertEqual(os.environ.get('MELOKEEP_USER'), 'dl-admin')
                self.assertNotIn('MUSICDL_USER', os.environ)
                self.assertNotIn('MELODOCK_PORT', os.environ)
                self.assertNotIn('MUSICDL_DATA_DIR', os.environ)

            migrated_env = env_path.read_text(encoding='utf-8')
            self.assertIn('MELOKEEP_USER="dl-admin"', migrated_env)
            self.assertIn('MELOKEEP_PASS="${MELOKEEP_SECRET}"', migrated_env)
            self.assertIn('MELOKEEP_PORT="${MELOKEEP_CUSTOM_PORT}"', migrated_env)
            self.assertNotIn('MUSICDL_', migrated_env)
            self.assertNotIn('MELODOCK_', migrated_env)


class EntrypointSymlinkSafetyTests(unittest.TestCase):
    def test_repair_owner_skips_symlink_without_chown_or_chmod(self):
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / 'sensitive.txt'
            target.write_text('secret', encoding='utf-8')

            with (
                mock.patch.object(Path, 'is_symlink', return_value=True),
                mock.patch.object(docker_entrypoint, 'safe_chmod') as mock_safe_chmod,
                mock.patch('os.chown', create=True) as mock_chown,
                mock.patch('os.chmod') as mock_chmod,
            ):
                docker_entrypoint.repair_owner(target, 10001, 10001)
                mock_safe_chmod.assert_not_called()
                mock_chown.assert_not_called()
                mock_chmod.assert_not_called()

    def test_safe_chmod_never_follows_symlink_when_o_nofollow_reports_eloop(self):
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / 'swap-race.txt'
            target.write_text('data', encoding='utf-8')

            fake_stat = mock.MagicMock()
            fake_stat.st_mode = stat.S_IFREG | 0o400

            with (
                mock.patch.object(Path, 'is_symlink', return_value=False),
                mock.patch.object(Path, 'lstat', return_value=fake_stat),
                mock.patch.object(os, 'supports_follow_symlinks', set(), create=True),
                mock.patch.object(os, 'O_NOFOLLOW', 0x20000, create=True),
                mock.patch.object(os, 'fchmod', create=True) as mock_fchmod,
                mock.patch('os.open', side_effect=OSError(errno.ELOOP, 'Too many levels of symbolic links')),
                mock.patch('os.chmod') as mock_chmod,
            ):
                docker_entrypoint.safe_chmod(target, 0o600, is_dir=False)
                mock_fchmod.assert_not_called()
                mock_chmod.assert_not_called()

    def test_safe_chmod_uses_o_nofollow_fchmod_for_regular_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / 'old-state'
            target.write_text('data', encoding='utf-8')

            fake_stat = mock.MagicMock()
            fake_stat.st_mode = stat.S_IFREG | 0o400

            with (
                mock.patch.object(Path, 'is_symlink', return_value=False),
                mock.patch.object(Path, 'lstat', return_value=fake_stat),
                mock.patch.object(os, 'supports_follow_symlinks', set(), create=True),
                mock.patch.object(os, 'O_NOFOLLOW', 0x20000, create=True),
                mock.patch.object(os, 'fchmod', create=True) as mock_fchmod,
                mock.patch('os.open', return_value=42) as mock_open,
                mock.patch('os.fstat', return_value=fake_stat),
                mock.patch('os.close') as mock_close,
                mock.patch('os.chmod') as mock_chmod,
            ):
                docker_entrypoint.safe_chmod(target, 0o600, is_dir=False)
                mock_open.assert_called_once()
                _, flags = mock_open.call_args[0]
                self.assertTrue(flags & 0x20000)
                mock_fchmod.assert_called_once_with(42, 0o600)
                mock_close.assert_called_once_with(42)
                mock_chmod.assert_not_called()


if __name__ == '__main__':
    unittest.main()
