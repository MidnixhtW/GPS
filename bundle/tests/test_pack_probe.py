"""The traffic probe pair (plan Task 31, spec §7.4)."""

import json

import pytest
from valhalla import Actor

from privatenav_setup.pack.probe import pick_probe
from privatenav_setup.routing import build_routing
from privatenav_setup.segment_index import build_segments


@pytest.fixture(scope="module")
def built(tmp_path_factory, sample_pbf):
    config = build_routing(sample_pbf, tmp_path_factory.mktemp("probe"))
    return config, build_segments(config)


def test_probe_on_fixture(built):
    config, segments = built
    probe = pick_probe(config, segments, relaxed=True)
    assert probe is not None
    by_key = {s.key: s for s in segments}
    ways = {by_key[k].way_id for k in probe["segments"]}
    assert len(ways) == 1 and ways <= {100, 102}
    assert set(probe) == {"from", "to", "segments"}
    assert all(len(p) == 2 for p in (probe["from"], probe["to"]))
    # The pair routes over exactly those segments, in order.
    actor = Actor(str(config))
    req = {"locations": [{"lat": probe["from"][0], "lon": probe["from"][1]}, {"lat": probe["to"][0], "lon": probe["to"][1]}],
           "costing": "auto"}
    shape = json.loads(actor.route(json.dumps(req)))["trip"]["legs"][0]["shape"]
    edges = json.loads(actor.trace_attributes(json.dumps(
        {"encoded_polyline": shape, "costing": "auto", "shape_match": "edge_walk",
         "filters": {"attributes": ["edge.id"], "action": "include"}})))["edges"]
    by_edge = {s.edge_id: s.key for s in segments}
    assert [by_edge[e["id"]] for e in edges] == probe["segments"]


def test_probe_strict_rules(built):
    config, segments = built
    # Real packs: a primary or secondary way 1-3 km long. On the grid only the secondary columns (1.1 km) qualify.
    probe = pick_probe(config, segments)
    by_key = {s.key: s for s in segments}
    assert probe is not None
    assert {by_key[k].road_class for k in probe["segments"]} <= {"primary", "secondary"}
    assert {by_key[k].way_id for k in probe["segments"]} <= {103, 104, 105}


def test_probe_none_when_no_candidates(built):
    config, _ = built
    assert pick_probe(config, []) is None
    assert pick_probe(config, [], relaxed=True) is None


def test_probe_deterministic_with_seed(built):
    config, segments = built
    assert pick_probe(config, segments, seed=3, relaxed=True) == pick_probe(config, segments, seed=3, relaxed=True)
    assert pick_probe(config, segments, seed=0, relaxed=True) == pick_probe(config, list(reversed(segments)), seed=0, relaxed=True)
