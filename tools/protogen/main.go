// Command protogen generates Kotlin data classes from the Go structs in a
// Crush source checkout's internal/proto package (design decision D20).
//
// Usage: protogen -src <crush-src-dir> -out <Proto.kt> -tag <vX.Y.Z>
package main

import (
	"flag"
	"fmt"
	"os"
	"path/filepath"
)

func main() {
	src := flag.String("src", "", "Crush source checkout (contains internal/proto)")
	out := flag.String("out", "", "output Kotlin file")
	tag := flag.String("tag", "", "Crush tag recorded in the generated header")
	pkg := flag.String("package", "dev.ilgax.crushmobile.api.model", "Kotlin package")
	flag.Parse()
	if *src == "" || *out == "" || *tag == "" {
		flag.Usage()
		os.Exit(2)
	}
	code, err := Generate(filepath.Join(*src, "internal", "proto"), *tag, *pkg)
	if err != nil {
		fmt.Fprintln(os.Stderr, "protogen:", err)
		os.Exit(1)
	}
	if err := os.MkdirAll(filepath.Dir(*out), 0o755); err != nil {
		fmt.Fprintln(os.Stderr, "protogen:", err)
		os.Exit(1)
	}
	if err := os.WriteFile(*out, []byte(code), 0o644); err != nil {
		fmt.Fprintln(os.Stderr, "protogen:", err)
		os.Exit(1)
	}
}
