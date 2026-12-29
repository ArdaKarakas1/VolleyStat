"""The committed OpenAPI snapshot (docs/openapi-local-dev.json) must describe the running app."""
import json
from pathlib import Path

from app.main import create_app

SNAPSHOT = Path(__file__).resolve().parents[2] / "docs" / "openapi-local-dev.json"
REGENERATE = (
    "docs/openapi-local-dev.json is stale. Regenerate it from the backend folder with:\n"
    "python -c \"import json, pathlib, tempfile; from app.main import create_app; "
    "pathlib.Path('../docs/openapi-local-dev.json').write_text(json.dumps(create_app(tempfile.mkdtemp(), analyzer='none')"
    ".openapi(), indent=2, ensure_ascii=False) + '\\n', encoding='utf-8', newline='\\n')\""
)
# (path, method) of every route of docs/API_V1.md. A regenerated snapshot can not silently lose one.
CONTRACT_ROUTES = [
    ("/v1/health", "get"),
    ("/v1/matches", "post"),
    ("/v1/matches", "get"),
    ("/v1/matches/{match_id}", "get"),
    ("/v1/matches/{match_id}/rules", "put"),
    ("/v1/videos/{video_id}/analyses", "post"),
    ("/v1/analyses/{job_id}", "get"),
    ("/v1/videos/{video_id}/analyses/latest", "get"),
    ("/v1/analyses/{job_id}/cancel", "post"),
    ("/v1/analyses/{job_id}/rallies", "get"),
    ("/v1/analyses/{job_id}/review-cards", "get"),
    ("/v1/review-cards/{card_id}/decisions", "post"),
    ("/v1/review-cards/{card_id}/reopen", "post"),
    ("/v1/videos/{video_id}/content", "get"),
    ("/v1/matches/{match_id}/report", "get"),
    ("/v1/analyses/{job_id}/rallies", "post"),
    ("/v1/rallies/{rally_id}/move", "post"),
    ("/v1/rallies/{rally_id}/split", "post"),
    ("/v1/rallies/{rally_id}/merge-previous", "post"),
    ("/v1/analyses/{job_id}/rally-list/confirm", "post"),
    ("/v1/auth/register", "post"),
    ("/v1/auth/login", "post"),
    ("/v1/auth/logout", "post"),
    ("/v1/me", "get"),
    ("/v1/me/display-name", "put"),
    ("/v1/me/password", "put"),
    ("/v1/me/delete", "post"),
    ("/v1/teams", "get"),
    ("/v1/teams/{team_id}", "put"),
    ("/v1/teams/{team_id}", "get"),
    ("/v1/teams/{team_id}/settings", "put"),
    ("/v1/teams/{team_id}/seats", "put"),
    ("/v1/teams/{team_id}/members/{user_id}/jersey", "put"),
    ("/v1/teams/{team_id}/members/{user_id}", "delete"),
    ("/v1/teams/{team_id}/blocks", "get"),
    ("/v1/teams/{team_id}/blocks/{user_id}", "delete"),
    ("/v1/teams/{team_id}/joins-seen", "post"),
    ("/v1/teams/{team_id}/captain", "post"),
    ("/v1/teams/{team_id}", "delete"),
    ("/v1/teams/{team_id}/logo", "put"),
    ("/v1/teams/{team_id}/logo", "delete"),
    ("/v1/teams/{team_id}/logo", "get"),
    ("/v1/links/resolve", "post"),
    ("/v1/teams/{team_id}/invite", "get"),
    ("/v1/teams/{team_id}/invite", "post"),
    ("/v1/teams/{team_id}/invite", "delete"),
    ("/v1/teams/{team_id}/live", "get"),
    ("/v1/join-attempts", "post"),
    ("/v1/join-attempts/{attempt_id}", "get"),
    ("/v1/join-attempts/{attempt_id}/ack", "post"),
    ("/v1/join-attempts/{attempt_id}/decision", "post"),
    ("/v1/join-attempts/{attempt_id}", "delete"),
]


def test_the_snapshot_is_the_openapi_document_of_the_app(storage):
    spec = create_app(storage, analyzer="none").openapi()
    assert SNAPSHOT.read_text(encoding="utf-8") == json.dumps(spec, indent=2, ensure_ascii=False) + "\n", REGENERATE


def test_the_openapi_document_does_not_depend_on_the_analyzer(storage):
    assert create_app(storage, analyzer="demo").openapi() == create_app(storage, analyzer="none").openapi()


def test_the_app_is_version_0_14_0_and_serves_every_route_of_the_contract(storage):
    spec = create_app(storage, analyzer="none").openapi()
    assert spec["info"]["version"] == "0.14.0"
    missing = [(path, method) for path, method in CONTRACT_ROUTES if method not in spec["paths"].get(path, {})]
    assert missing == []


def test_the_contract_lists_the_rule_values_the_server_accepts(storage):
    schema = create_app(storage, analyzer="none").openapi()["components"]["schemas"]["MatchRulesInput"]
    assert {name: field["enum"] for name, field in schema["properties"].items()} == {
        "setsToWin": [2, 3], "setTarget": [25, 21, 15], "decidingSetTarget": [25, 21, 15]}
    assert schema["additionalProperties"] is False


def test_a_rule_change_names_the_rule_its_user_saw(storage):
    schemas = create_app(storage, analyzer="none").openapi()["components"]["schemas"]
    change = schemas["MatchRulesChange"]
    assert set(change["required"]) == {"setsToWin", "setTarget", "decidingSetTarget", "expectedRules"}
    assert change["properties"]["expectedRules"] == {"$ref": "#/components/schemas/MatchRulesInput"}
    assert change["additionalProperties"] is False


def test_the_routes_that_answer_by_the_name_of_the_app_say_so(storage):
    """A job whose list a person made reads differently for an app that does not name itself (ADR-0124)."""
    paths = create_app(storage, analyzer="none").openapi()["paths"]
    named = {(path, method): parameter["required"] for path, methods in paths.items() for method, operation in methods.items()
             for parameter in operation.get("parameters", ()) if parameter["name"] == "X-VolleyStat-App"}
    assert named == {("/v1/videos/{video_id}/analyses", "post"): False, ("/v1/videos/{video_id}/analyses/latest", "get"): False,
                     ("/v1/analyses/{job_id}", "get"): False, ("/v1/matches/{match_id}/report", "get"): False,
                     ("/v1/matches", "get"): False}


def test_the_routes_that_need_a_session_say_so_and_the_others_do_not(storage):
    spec = create_app(storage, analyzer="none").openapi()
    public = {("/v1/health", "get"), ("/v1/auth/register", "post"), ("/v1/auth/login", "post"),
              ("/v1/links/resolve", "post")}
    operations = {(path, method): operation for path, methods in spec["paths"].items() for method, operation in methods.items()}
    assert {key for key, operation in operations.items() if "security" not in operation} == public
    assert all(operation["security"] == [{"HTTPBearer": []}] for key, operation in operations.items() if key not in public)
    assert spec["components"]["securitySchemes"]["HTTPBearer"]["scheme"] == "bearer"


def test_the_join_routes_show_the_bodies_that_they_check_after_the_session(storage):
    """These routes read the session before the fields, so FastAPI does not check the body and knows its form only
    from what the route says."""
    spec = create_app(storage, analyzer="none").openapi()

    def body_of(path):
        operation = spec["paths"][path]["post"]
        assert "422" in operation["responses"]
        return operation["requestBody"].get("required", False), operation["requestBody"]["content"]["application/json"]["schema"]

    required, claim = body_of("/v1/join-attempts")
    assert required and claim["required"] == ["link"] and claim["additionalProperties"] is False
    # Written out where it stands: a reference into a list of definitions would lead nowhere in this document.
    assert set(claim["properties"]["link"]["properties"]) == {"token", "code"}
    required, decision = body_of("/v1/join-attempts/{attempt_id}/decision")
    assert required and decision["required"] == ["decision"]
    assert decision["properties"]["decision"]["enum"] == ["ACCEPT", "REJECT", "TIMEOUT"]
    required, ack = body_of("/v1/join-attempts/{attempt_id}/ack")
    assert not required and ack["properties"] == {} and ack["additionalProperties"] is False
    assert not body_of("/v1/teams/{team_id}/invite")[0]
    assert "$defs" not in json.dumps(spec)
    # The two answers of a claim: a new attempt, and the one that is open already.
    assert {"200", "201"} <= set(spec["paths"]["/v1/join-attempts"]["post"]["responses"])
    for path in ("/v1/join-attempts/{attempt_id}", "/v1/teams/{team_id}/live"):
        query = {each["name"]: each["schema"] for each in spec["paths"][path]["get"]["parameters"] if each["in"] == "query"}
        assert query["view"]["maxLength"] == 200
        assert (query["wait"]["minimum"], query["wait"]["maximum"], query["wait"]["default"]) == (0, 15, 15)
