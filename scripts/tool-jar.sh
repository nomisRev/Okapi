# Sourced by fuzz.sh and mutate.sh. `jar <group/path> <artifact> <version> <sha256>` prints the path of a jar from Maven
# Central, kept in build/tools, and fails when its SHA-256 is not the one pinned here.
jar() {
  local file="$TOOLS/$2-$3.jar"
  if [ ! -f "$file" ]; then
    mkdir -p "$TOOLS"
    curl -fsSL -o "$file.part" "https://repo1.maven.org/maven2/$1/$2/$3/$2-$3.jar" || return 1
    mv "$file.part" "$file"
  fi
  if [ "$(shasum -a 256 "$file" | cut -c1-64)" != "$4" ]; then
    echo "$file is not the jar that was pinned: removed" >&2
    rm -f "$file"
    return 1
  fi
  echo "$file"
}
TOOLS="$(cd "$(dirname "$0")/.." && pwd)/build/tools"
