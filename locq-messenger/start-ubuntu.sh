#!/usr/bin/env bash
cd "$(dirname "${BASH_SOURCE[0]}")"
(sleep 1 && command -v xdg-open >/dev/null && xdg-open http://localhost:8080) &
exec erl -pa ebin -s locq_app start
