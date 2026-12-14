import tomllib

import pytest

from conftest import FIX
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


def test_bundled_example_loads():
    from conftest import BUNDLE

    cfg = load_bundle_config(BUNDLE / "private-nav.example.toml")
    assert cfg.state == "georgia"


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
