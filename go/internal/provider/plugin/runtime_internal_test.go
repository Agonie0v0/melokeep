package plugin

import "testing"

func TestHeapGrowthExceeded(t *testing.T) {
	const limit = 256 << 20
	cases := []struct {
		name     string
		baseline uint64
		current  uint64
		want     bool
	}{
		{"no growth", 100 << 20, 100 << 20, false},
		{"growth below limit", 100 << 20, 100<<20 + limit - 1, false},
		{"growth at limit", 100 << 20, 100<<20 + limit, false},
		{"growth above limit", 100 << 20, 100<<20 + limit + 1, true},
		{"heap shrank after GC", 300 << 20, 100 << 20, false},
		{"zero baseline large alloc", 0, limit + 1, true},
	}
	for _, tc := range cases {
		if got := heapGrowthExceeded(tc.baseline, tc.current, limit); got != tc.want {
			t.Errorf("%s: heapGrowthExceeded(%d, %d, %d) = %v, want %v",
				tc.name, tc.baseline, tc.current, limit, got, tc.want)
		}
	}
	if got := readHeapAlloc(); got == 0 {
		t.Fatal("expected readHeapAlloc to report a non-zero heap for the test process")
	}
	if MaxPluginHeapGrowth != 256<<20 {
		t.Fatalf("expected MaxPluginHeapGrowth to stay 256 MiB, got %d", MaxPluginHeapGrowth)
	}
}
