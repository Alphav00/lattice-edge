# L11 Settings Pack (do not apply from code seat)

Owner of record: Daphne (@Alphav00). Worker seat: Chi Ka Starr (@Alphav00, same account).

## Main ruleset (Alphav00/lattice-edge, target: main)

```json
{
  "name": "main-protection",
  "target": "branch",
  "enforcement": "active",
  "conditions": { "ref_name": { "include": ["refs/heads/main"], "exclude": [] } },
  "rules": [
    { "type": "pull_request", "parameters": { "required_approving_review_count": 1, "dismiss_stale_reviews_on_push": true, "require_code_owner_review": true, "require_last_push_approval": true, "required_review_thread_resolution": true } },
    { "type": "required_status_checks", "parameters": { "required_status_checks": [ { "context": "ontology", "integration_id": null }, { "context": "build", "integration_id": null }, { "context": "pr-gatekeeper", "integration_id": null } ], "strict_required_status_checks_policy": true } },
    { "type": "non_fast_forward" },
    { "type": "deletion" }
  ],
  "bypass_actors": []
}
```

Apply:
```
gh api repos/Alphav00/lattice-edge/rulesets --method POST --input main-ruleset.json
```

## Tag ruleset (target: v*)

```json
{
  "name": "v-tag-protection",
  "target": "tag",
  "enforcement": "active",
  "conditions": { "ref_name": { "include": ["refs/tags/v*"], "exclude": [] } },
  "rules": [
    { "type": "creation" },
    { "type": "update" },
    { "type": "deletion" }
  ],
  "bypass_actors": [ { "actor_id": 213715553, "actor_type": "User", "bypass_mode": "always" } ]
}
```

Apply:
```
gh api repos/Alphav00/lattice-edge/rulesets --method POST --input v-tag-ruleset.json
```

## Empty bypass list check (read-only)
```
gh api repos/Alphav00/lattice-edge/rulesets --jq '.[] | {name, bypass_actors}'
```

## release-signing environment
```
gh api repos/Alphav00/lattice-edge/environments/release-signing --method PUT --field wait_timer=0 --field prevent_self_review=true --field reviewers='[{"type":"User","id":213715553}]'
```
Required reviewers: Daphne and Chi (both @Alphav00). Admin bypass OFF.

## Read-only drift check
```
gh api repos/Alphav00/lattice-edge/commits/main --jq '.sha'
```
Compare to recorded head `463c6ad7a52e6a6fce8a1ff8f35ad1bd2432f179`.
