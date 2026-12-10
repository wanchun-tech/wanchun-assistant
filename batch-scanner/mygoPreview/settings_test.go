package main

import "testing"

func TestAppVersion(t *testing.T) {
	version := appVersion()
	if version == "" {
		t.Fatal("mygo.json has no version")
	}
	build, ok := appBuildNumber(version)
	if !ok {
		t.Fatalf("version %q has no build number", version)
	}
	if build <= 0 {
		t.Fatalf("version %q gave build number %d", version, build)
	}
}

func TestAppBuildNumber(t *testing.T) {
	cases := []struct {
		version string
		build   int
		ok      bool
	}{
		{"0.7.11", 711, true},
		{"1.2.3", 10203, true},
		{"0.7", 0, false},
		{"0.7.11.1", 0, false},
		{"0.7.x", 0, false},
		{"", 0, false},
	}
	for _, c := range cases {
		build, ok := appBuildNumber(c.version)
		if build != c.build || ok != c.ok {
			t.Errorf("appBuildNumber(%q) = %d, %v; want %d, %v", c.version, build, ok, c.build, c.ok)
		}
	}
}
