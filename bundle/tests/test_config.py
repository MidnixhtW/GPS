import tomllib

import pytest

from conftest import BUNDLE, FIX
from privatenav_setup.config import ConfigError, extract_urls, load_bundle_config
from privatenav_setup.states import US_STATES


def write_patched(tmp_path, patch):
    data = tomllib.loads((FIX / "private-nav.toml").read_text())
    data.update(patch)
    lines = []
    for k, v in data.items():
        if k != "feeds":
            lines.append(f"{k} = {v!r}".replace("'", '"'))
    for f in data.get("feeds", []):
        lines.append("[[feeds]]")
        lines += [f'{k} = "{v}"' for k, v in f.items()]
    p = tmp_path / "private-nav.toml"
    p.write_text("\n".join(lines) + "\n")
    return p


def test_loads_example():
    cfg = load_bundle_config(FIX / "private-nav.toml")
    assert cfg.state == "georgia" and cfg.domain == "nav.example.org"
    assert cfg.name == "Georgia Private Nav" and cfg.acme_email == "ops@example.org"
    assert cfg.feeds[0]["kind"] == "ibi511" and cfg.extract_url is None


def test_bundled_example_needs_a_real_key(tmp_path):
    """The example as shipped fails on its placeholder key, and only on that."""
    from conftest import BUNDLE

    text = (BUNDLE / "private-nav.example.toml").read_text()
    with pytest.raises(ConfigError, match="api_key"):
        load_bundle_config(BUNDLE / "private-nav.example.toml")
    p = tmp_path / "c.toml"
    p.write_text(text.replace("your free 511GA developer key", "a1b2c3d4e5"))
    assert load_bundle_config(p).state == "georgia"


@pytest.mark.parametrize("key", ["your free 511GA developer key", "abc def", "abc\\tdef", "YOUR-KEY-HERE"])
def test_placeholder_or_spaced_api_key_rejected(tmp_path, key):
    with pytest.raises(ConfigError, match="api_key"):
        load_bundle_config(write_patched(tmp_path, {"feeds": [
            {"kind": "ibi511", "name": "a", "url": "https://x", "api_key": key}]}))


def write_value(tmp_path, key, value):
    """The fixture config with one top-level string set to `value` exactly
    (control characters included, written as TOML escapes)."""
    import json

    lines = [l for l in (FIX / "private-nav.toml").read_text().splitlines() if not l.startswith(f"{key} =")]
    p = tmp_path / "v.toml"
    p.write_text(f"{key} = {json.dumps(value)}\n" + "\n".join(lines) + "\n")
    return p


@pytest.mark.parametrize("domain", [
    "nav.example.org\nEVIL=1", "nav.exa\rmple.org", "nav.example.org\x00", "nav example.org", "nav.example.org:8443", "-nav.example.org",
    "nav..example.org", "nav.exa_mple.org", "a" * 64 + ".org", "nav.example.org\\",
])
def test_domain_must_be_a_hostname(tmp_path, domain):
    with pytest.raises(ConfigError, match="domain"):
        load_bundle_config(write_value(tmp_path, "domain", domain))


@pytest.mark.parametrize("email", ["ops@example.org\nX=1", "ops@exa\tmple.org", "ops @example.org", "no-at-sign"])
def test_acme_email_checked(tmp_path, email):
    with pytest.raises(ConfigError, match="acme_email"):
        load_bundle_config(write_value(tmp_path, "acme_email", email))


def test_hostname_variants_accepted(tmp_path):
    for d in ("nav.example.org", "NAV.Example.org", "x1-2.example.co.uk", "localhost"):
        assert load_bundle_config(write_patched(tmp_path, {"domain": d})).domain == d


def write_memory(tmp_path, memory: str):
    p = tmp_path / "m.toml"
    p.write_text((FIX / "private-nav.toml").read_text().replace("[[feeds]]", memory + "\n[[feeds]]"))
    return p


def test_memory_keys(tmp_path):
    cfg = load_bundle_config(FIX / "private-nav.toml")
    assert cfg.memory == {}
    cfg = load_bundle_config(write_memory(tmp_path, '[memory]\ntiles_heap = "6g"\nphoton_heap = "2048m"\nphoton_import_heap = "4G"'))
    assert cfg.memory == {"tiles_heap": "6g", "photon_heap": "2048m", "photon_import_heap": "4G"}


@pytest.mark.parametrize("memory", [
    '[memory]\ntiles_heap = "lots"', '[memory]\ntiles_heap = "6g\\nX=1"', '[memory]\ntiles_heap = 6',
    '[memory]\nphoton_heapp = "2g"', '[memory]\ntiles_heap = "0g"',
])
def test_memory_rejects_bad(tmp_path, memory):
    with pytest.raises(ConfigError, match="memory"):
        load_bundle_config(write_memory(tmp_path, memory))


@pytest.mark.parametrize(
    "patch,field",
    [
        ({"state": "gorgia"}, "state"),
        ({"domain": ""}, "domain"),
        ({"domain": "https://x.org"}, "domain"),
        ({"domain": "x.org/nav"}, "domain"),
        ({"name": ""}, "name"),
        ({"feeds": [{"kind": "ibi511", "name": "a", "url": "http://x", "api_key": "k"}]}, "https"),
        ({"feeds": [{"kind": "pigeon", "name": "a", "url": "https://x"}]}, "kind"),
        ({"feeds": [{"kind": "ibi511", "name": "a", "url": "https://x"}]}, "api_key"),
        ({"feeds": [{"kind": "wzdx", "name": "a", "url": "https://x"}, {"kind": "wzdx", "name": "a", "url": "https://y"}]}, "name"),
    ],
)
def test_rejects(tmp_path, patch, field):
    with pytest.raises(ConfigError) as e:
        load_bundle_config(write_patched(tmp_path, patch))
    assert field in str(e.value)


def test_missing_domain(tmp_path):
    p = tmp_path / "c.toml"
    p.write_text('state = "georgia"\nname = "x"\n')
    with pytest.raises(ConfigError, match="domain"):
        load_bundle_config(p)


def test_typo_suggests(tmp_path):
    with pytest.raises(ConfigError) as e:
        load_bundle_config(write_patched(tmp_path, {"state": "gorgia"}))
    assert "georgia" in str(e.value)


def test_states():
    assert len(US_STATES) == 51
    assert {"georgia", "new-york", "north-carolina", "district-of-columbia"} <= US_STATES


def test_geofabrik_urls():
    cfg = load_bundle_config(FIX / "private-nav.toml")
    u = extract_urls(cfg)
    assert u["pbf"] == "https://download.geofabrik.de/north-america/us/georgia-latest.osm.pbf"
    assert u["md5"] == "https://download.geofabrik.de/north-america/us/georgia-latest.osm.pbf.md5"
    assert u["poly"] == "https://download.geofabrik.de/north-america/us/georgia.poly"


def test_extract_url_override(tmp_path):
    cfg = load_bundle_config(write_patched(tmp_path, {"extract_url": "https://mirror.example/ga.osm.pbf"}))
    assert extract_urls(cfg) == {
        "pbf": "https://mirror.example/ga.osm.pbf",
        "md5": "https://mirror.example/ga.osm.pbf.md5",
        "poly": None,
    }


def test_camera_alerts_default_false(tmp_path):
    assert load_bundle_config(FIX / "private-nav.toml").camera_alerts is False


@pytest.mark.parametrize("value, ok", [("true", True), ("false", False), ('"yes"', None), ("1", None)])
def test_camera_alerts_must_be_bool(tmp_path, value, ok):
    p = tmp_path / "private-nav.toml"
    p.write_text((FIX / "private-nav.toml").read_text().replace("[[feeds]]", f"camera_alerts = {value}\n\n[[feeds]]", 1))
    if ok is None:
        with pytest.raises(ConfigError, match="camera_alerts"):
            load_bundle_config(p)
    else:
        assert load_bundle_config(p).camera_alerts is ok


def test_pack_mirror_default_false(tmp_path):
    cfg = load_bundle_config(FIX / "private-nav.toml")
    assert cfg.pack_mirror is False
    p = tmp_path / "c.toml"
    p.write_text((FIX / "private-nav.toml").read_text().replace('acme_email', 'pack_mirror = true\nacme_email'))
    assert load_bundle_config(p).pack_mirror is True
    p.write_text((FIX / "private-nav.toml").read_text().replace('acme_email', 'pack_mirror = "yes"\nacme_email'))
    with pytest.raises(ConfigError, match="pack_mirror"):
        load_bundle_config(p)


def test_example_mentions_pack_mirror():
    text = (BUNDLE / "private-nav.example.toml").read_text()
    assert "# pack_mirror = false" in text

