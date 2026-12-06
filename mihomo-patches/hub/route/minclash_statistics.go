package route

import (
	"crypto/rand"
	"encoding/hex"
	"time"

	"github.com/metacubex/chi/render"
	"github.com/metacubex/http"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

var minclashSession = func() string {
	var entropy [8]byte
	_, _ = rand.Read(entropy[:])
	return time.Now().UTC().Format(time.RFC3339Nano) + "-" + hex.EncodeToString(entropy[:])
}()

func minclashStatistics(w http.ResponseWriter, r *http.Request) {
	manager := statistic.DefaultManager
	up, down := manager.Total()
	data := struct {
		Session       string                       `json:"session"`
		UploadTotal   int64                        `json:"uploadTotal"`
		DownloadTotal int64                        `json:"downloadTotal"`
		Connections   *int                         `json:"connections,omitempty"`
		Memory        uint64                       `json:"memory,omitempty"`
		Apps          *[]statistic.AppTrafficTotal `json:"apps,omitempty"`
	}{Session: minclashSession, UploadTotal: up, DownloadTotal: down}
	query := r.URL.Query()
	if query.Get("details") == "1" {
		count := manager.ActiveCount()
		data.Connections = &count
		data.Memory = manager.Memory()
	}
	if query.Get("apps") == "1" {
		apps := manager.AppTrafficTotals()
		data.Apps = &apps
	}
	render.JSON(w, r, data)
}
