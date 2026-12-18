// SPDX-License-Identifier: GPL-3.0-or-later
package nfprobeliteapi

import "testing"

func TestSessionContract(t *testing.T) {
 if Version()!="WP_NF_PROBE_V1"{t.Fatal("version mismatch")}
 s:=NewSession()
 if _,err:=s.Run("synthetic-private-value");err==nil||err.Error()!="INVALID_CONFIG"{t.Fatal("invalid configuration not redacted")}
 if _,err:=s.Run("{}");err==nil||err.Error()!="INVALID_CONFIG"{t.Fatal("session reuse accepted")}
 s=NewSession()
 s.Cancel();s.Cancel()
 if _,err:=s.Run("{}");err==nil||err.Error()!="CANCELLED"{t.Fatal("cancel not propagated")}
}
