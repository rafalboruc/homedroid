#!/usr/bin/env python3
"""Read-only end-to-end acceptance test for HomeDroid MCP -> Fedora HARS -> NODEs."""
from __future__ import annotations
import json, os, sys, urllib.error, urllib.request
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

MCP_URL = os.environ["MCP_URL"]
MCP_TOKEN = os.environ["MCP_TOKEN"]
OUT = Path(os.environ.get("REPORT_DIR", "hars-acceptance-report"))
OUT.mkdir(parents=True, exist_ok=True)

class MCPFailure(RuntimeError): pass

class MCPClient:
    def __init__(self): self.session_id = None; self.request_id = 0
    def request(self, method, params=None, notification=False):
        self.request_id += 1
        payload = {"jsonrpc":"2.0","method":method}
        if not notification: payload["id"] = self.request_id
        if params is not None: payload["params"] = params
        headers = {"Authorization":f"Bearer {MCP_TOKEN}","Content-Type":"application/json",
                   "Accept":"application/json, text/event-stream"}
        if self.session_id: headers["Mcp-Session-Id"] = self.session_id
        req = urllib.request.Request(MCP_URL, data=json.dumps(payload).encode(),
                                     headers=headers, method="POST")
        try:
            with urllib.request.urlopen(req, timeout=30) as response:
                self.session_id = response.headers.get("Mcp-Session-Id") or self.session_id
                raw = response.read().decode("utf-8","replace")
        except urllib.error.HTTPError as exc:
            raise MCPFailure(f"{method}: HTTP {exc.code}: {exc.read().decode('utf-8','replace')[:500]}") from exc
        except Exception as exc: raise MCPFailure(f"{method}: {exc}") from exc
        if notification or not raw.strip(): return None
        try: return json.loads(raw)
        except json.JSONDecodeError:
            for line in reversed([x[6:] for x in raw.splitlines() if x.startswith("data: ")]):
                try: return json.loads(line)
                except json.JSONDecodeError: pass
        raise MCPFailure(f"{method}: invalid JSON/SSE response")
    def call(self, name, arguments=None):
        response = self.request("tools/call", {"name":name,"arguments":arguments or {}})
        if not isinstance(response,dict): raise MCPFailure(f"{name}: empty response")
        if response.get("error"): raise MCPFailure(f"{name}: {response['error']}")
        result = response.get("result")
        if not isinstance(result,dict): raise MCPFailure(f"{name}: missing result")
        if result.get("isError") is True: raise MCPFailure(f"{name}: {result.get('content')}")
        texts = [x.get("text","") for x in result.get("content",[])
                 if isinstance(x,dict) and x.get("type")=="text"]
        if len(texts)==1:
            try: return json.loads(texts[0])
            except json.JSONDecodeError: return texts[0]
        return {"content":result.get("content",[])}

checks=[]; data={}
def record(name, ok, detail, value=None):
    checks.append({"name":name,"ok":bool(ok),"detail":str(detail)})
    print(f"[{'PASS' if ok else 'FAIL'}] {name}: {detail}",flush=True)
    if value is not None: data[name]=value

def main():
    started=datetime.now(timezone.utc); client=MCPClient(); tools={}
    try:
        init=client.request("initialize",{"protocolVersion":"2025-03-26","capabilities":{},
            "clientInfo":{"name":"homedroid-hars-acceptance-runner","version":"2.0"}})
        protocol=((init or {}).get("result") or {}).get("protocolVersion")
        record("mcp_initialize",protocol=="2025-03-26",f"protocolVersion={protocol}",init)
        client.request("notifications/initialized",notification=True)
        listed=client.request("tools/list",{})
        raw=((listed or {}).get("result") or {}).get("tools")
        if not isinstance(raw,list): raise MCPFailure("tools/list missing result.tools[]")
        tools={x["name"]:x for x in raw if isinstance(x,dict) and x.get("name")}
        required={"get_status","list_services","list_modules","list_deployments","network_info",
                  "hars_gateway_status","list_nodes","get_node_status","get_node_reading","get_diagnostic_catalog"}
        missing=sorted(required-set(tools))
        record("tool_discovery",not missing,f"{len(tools)} tools discovered; missing={missing}",
               [{"name":n,"inputSchema":t.get("inputSchema",{})} for n,t in tools.items()])

        for name in ("get_status","list_services","list_modules","list_deployments","network_info"):
            if name not in tools: record("homedroid_"+name,False,"tool missing"); continue
            try:
                value=client.call(name)
                record("homedroid_"+name,isinstance(value,(dict,list,str)),"read-only call returned data",value)
            except Exception as exc: record("homedroid_"+name,False,str(exc))

        try:
            gateway=client.call("hars_gateway_status")
            ok=(isinstance(gateway,dict) and gateway.get("enabled") is True
                and gateway.get("hostConfigured") is True and gateway.get("catalogSource")=="FEDORA"
                and isinstance(gateway.get("catalogTools"),int) and gateway.get("catalogTools",0)>0
                and gateway.get("lastError") in (None,""))
            record("hars_gateway",ok,json.dumps(gateway,ensure_ascii=False),gateway)
        except Exception as exc: record("hars_gateway",False,str(exc))

        try:
            inventory=client.call("list_nodes")
            names={n.get("name") for n in inventory.get("nodes",[])} if isinstance(inventory,dict) else set()
            record("hars_node_inventory",{"SORTOWNIK","ZASYP"}.issubset(names),
                   f"nodes={sorted(str(x) for x in names)}",inventory)
        except Exception as exc: record("hars_node_inventory",False,str(exc))

        for node in ("SORTOWNIK","ZASYP"):
            try:
                status=client.call("get_node_status",{"node":node})
                obj=status.get("node",{}) if isinstance(status,dict) else {}
                can=obj.get("can",{}); wifi=obj.get("wifi",{}); age=obj.get("age_seconds")
                ok=(status.get("ok") is True and status.get("source")=="LIVE"
                    and obj.get("name")==node and obj.get("status")=="ONLINE"
                    and can.get("status")=="ONLINE" and wifi.get("status")=="ONLINE"
                    and isinstance(age,(int,float)) and age<15)
                detail=(f"source={status.get('source')}, status={obj.get('status')}, "
                        f"CAN={can.get('status')}, Wi-Fi={wifi.get('status')}, age={age}s, "
                        f"IP={wifi.get('source_ip')}")
                record("node_"+node.lower()+"_live_status",ok,detail,status)
            except Exception as exc: record("node_"+node.lower()+"_live_status",False,str(exc))

        try:
            catalog=client.call("get_diagnostic_catalog")
            ok=isinstance(catalog,(dict,list)) and bool(catalog)
            record("diagnostic_catalog",ok,"catalogue retrieved; diagnostic commands not executed",catalog)
            if isinstance(catalog,dict) and "actuation_enabled" in catalog:
                record("actuation_guard",catalog.get("actuation_enabled") is False,
                       f"actuation_enabled={catalog.get('actuation_enabled')}")
        except Exception as exc: record("diagnostic_catalog",False,str(exc))

        reading_schema=tools.get("get_node_reading",{}).get("inputSchema",{}).get("properties",{}).get("reading",{})
        enum=reading_schema.get("enum") if isinstance(reading_schema,dict) else None
        if isinstance(enum,list) and enum:
            for node in ("SORTOWNIK","ZASYP"):
                for reading in enum:
                    try:
                        value=client.call("get_node_reading",{"node":node,"reading":reading})
                        record(f"reading_{node.lower()}_{reading}",isinstance(value,(dict,list,str)),
                               "allowlisted reading returned",value)
                    except Exception as exc: record(f"reading_{node.lower()}_{reading}",False,str(exc))
        else:
            record("reading_catalog_discovery",True,
                   "reading parameter has no enum; no guessed reading names were sent")

    except Exception as exc: record("runner_fatal",False,str(exc))
    finally:
        finished=datetime.now(timezone.utc)
        summary={"passed":sum(x["ok"] for x in checks),"failed":sum(not x["ok"] for x in checks),"total":len(checks)}
        report={"started_at":started.isoformat(),"finished_at":finished.isoformat(),
                "duration_seconds":round((finished-started).total_seconds(),3),
                "mcp_url":MCP_URL,"checks":checks,"data":data,"summary":summary}
        (OUT/"hars-acceptance.json").write_text(json.dumps(report,indent=2,ensure_ascii=False)+"\n")
        lines=["# HomeDroid-HARS MCP acceptance report","",f"- Started: {report['started_at']}",
               f"- Duration: {report['duration_seconds']} s",f"- MCP endpoint: {MCP_URL}","",
               f"## Summary: {summary['passed']} passed / {summary['failed']} failed / {summary['total']} total","",
               "| Check | Result | Detail |","|---|---:|---|"]
        for c in checks:
            detail=c["detail"].replace("|","/").replace("\n"," ")
            lines.append(f"| {c['name']} | {'PASS' if c['ok'] else 'FAIL'} | {detail} |")
        lines += ["","## Safety","",
          "Read-only MCP calls only. No run_diagnostic, run_diagnostic_sequence, PING/ACK, actuator, GPIO, restart, deployment, or configuration operation was invoked.",""]
        (OUT/"hars-acceptance.md").write_text("\n".join(lines))
        print(f"REPORT_DIR={OUT}"); print(f"SUMMARY={summary}")
    return 0 if checks and all(x["ok"] for x in checks) else 1

if __name__=="__main__": sys.exit(main())
