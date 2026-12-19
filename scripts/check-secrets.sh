#!/usr/bin/env bash
# Verifie qu'aucune cle d'API (Google Gemini : AIza... ou AQ.... ; Groq : gsk_...) n'est versionnee.
# A lancer avant chaque push.
set -u
PATTERN='AIza[0-9A-Za-z_-]{30,}|AQ\.[0-9A-Za-z_-]{30,}|gsk_[A-Za-z0-9]{10,}'
if git grep -nE "$PATTERN" -- . ':!scripts/check-secrets.sh' ':!.github/workflows/ci.yml'; then
  echo "ECHEC : une cle d'API est presente dans le depot." >&2
  exit 1
fi
echo "OK : aucune cle d'API detectee."
