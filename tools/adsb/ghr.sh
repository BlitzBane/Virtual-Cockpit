# Sourced by .github/workflows/adsb.yml. ghr runs a gh command and retries it with backoff.
# When the token's core rate limit is spent (HTTP 403 "API rate limit exceeded"), it sleeps
# until the limit resets instead of burning retries. Merges to main start several data
# workflows at once, which shares one installation limit; 16 Dec 2026 lost a day to that.
ghr() {
  local i reset wait
  for i in 1 2 3 4 5 6; do
    "$@" && return 0
    # /rate_limit does not count against the limit.
    reset=$(gh api rate_limit --jq 'if .resources.core.remaining == 0 then .resources.core.reset else 0 end' 2>/dev/null || echo 0)
    if [ "${reset:-0}" -gt 0 ]; then
      wait=$(( reset - $(date +%s) + 30 ))
      [ "$wait" -gt 3700 ] && wait=3700
      [ "$wait" -lt 30 ] && wait=30
      echo "rate limit spent; waiting ${wait}s for reset (try $i): $*"
    else
      wait=$(( i * 60 ))
      echo "failed; retry in ${wait}s (try $i): $*"
    fi
    sleep "$wait"
  done
  echo "::error::gave up after 6 tries: $*"
  return 1
}
