#!/usr/bin/env python3
"""Generate the synthetic DDS collections the path-finding tests run against.

Each collection is described below as domains, their ports and VLAN ranges, and which ports face
each other. Running this script rewrites the collection XML files next to it; commit both.

    python3 src/test/resources/topology/generate.py

Documents are embedded as plain XML in CDATA (8bit, text/plain) rather than gzip+base64, so a
fixture can be read and diffed in review. They carry no XML declaration, which may not follow the
whitespace before them. Nothing here describes a real network.
"""

from dataclasses import dataclass, field
from pathlib import Path

HERE = Path(__file__).parent
VERSION = "2026-01-01T00:00:00Z"
EXPIRES = "2099-01-01T00:00:00Z"
EVTS = "http://services.ogf.org/nsi/2013/12/descriptions/EVTS.A-GOLE"
AGGREGATOR = "urn:ogf:network:aggregator.example.net:2026:nsa"


@dataclass(frozen=True)
class Port:
    name: str
    vlans: str
    peer: tuple[str, str] | None = None  # (domain, port) on the far side of the link


@dataclass(frozen=True)
class Domain:
    name: str
    label_swapping: bool
    ports: list[Port] = field(default_factory=list)

    @property
    def network(self) -> str:
        return f"urn:ogf:network:{self.name}.example.net:2026:topology"

    @property
    def nsa(self) -> str:
        return f"urn:ogf:network:{self.name}.example.net:2026:nsa"


def port_id(domain: str, port: str) -> str:
    return f"urn:ogf:network:{domain}.example.net:2026:topology:{port}"


def port_group(domain: Domain, port: Port, direction: str) -> str:
    """A unidirectional port with its VLANs and, for a link, the far end it is an alias of."""
    far = {"in": "out", "out": "in"}[direction]
    alias = (
        f"""
                <nml:Relation type="http://schemas.ogf.org/nml/2013/05/base#isAlias">
                    <nml:PortGroup id="{port_id(*port.peer)}:{far}"/>
                </nml:Relation>"""
        if port.peer
        else ""
    )
    return f"""
            <nml:PortGroup id="{port_id(domain.name, port.name)}:{direction}" encoding="http://schemas.ogf.org/nml/2012/10/ethernet">
                <nml:LabelGroup labeltype="http://schemas.ogf.org/nml/2012/10/ethernet#vlan">{port.vlans}</nml:LabelGroup>{alias}
            </nml:PortGroup>"""


def topology_document(domain: Domain) -> str:
    def refs(direction: str) -> str:
        return "".join(
            f'\n                    <nml:PortGroup id="{port_id(domain.name, p.name)}:{direction}"/>' for p in domain.ports
        )

    bidirectional = "".join(
        f"""
    <nml:BidirectionalPort id="{port_id(domain.name, p.name)}">
        <nml:PortGroup id="{port_id(domain.name, p.name)}:in"/>
        <nml:PortGroup id="{port_id(domain.name, p.name)}:out"/>
    </nml:BidirectionalPort>"""
        for p in domain.ports
    )
    sd = f"{domain.network}:sd:EVTS.A-GOLE"
    return f"""<nml:Topology xmlns:nml="http://schemas.ogf.org/nml/2013/05/base#" xmlns:sd="http://schemas.ogf.org/nsi/2013/12/services/definition" id="{domain.network}" version="{VERSION}">
    <nml:name>{domain.name}</nml:name>{bidirectional}
    <sd:serviceDefinition id="{sd}">
        <name>EVTS.A-GOLE</name>
        <serviceType>{EVTS}</serviceType>
    </sd:serviceDefinition>
    <nml:Relation type="http://schemas.ogf.org/nml/2013/05/base#hasService">
        <nml:SwitchingService id="{domain.network}:switch:EVTS.A-GOLE" encoding="http://schemas.ogf.org/nml/2012/10/ethernet" labelSwapping="{str(domain.label_swapping).lower()}" labelType="http://schemas.ogf.org/nml/2012/10/ethernet#vlan">
            <nml:Relation type="http://schemas.ogf.org/nml/2013/05/base#hasInboundPort">{refs("in")}
            </nml:Relation>
            <nml:Relation type="http://schemas.ogf.org/nml/2013/05/base#hasOutboundPort">{refs("out")}
            </nml:Relation>
            <sd:serviceDefinition id="{sd}"/>
        </nml:SwitchingService>
    </nml:Relation>
    <nml:Relation type="http://schemas.ogf.org/nml/2013/05/base#hasInboundPort">{"".join(port_group(domain, p, "in") for p in domain.ports)}
    </nml:Relation>
    <nml:Relation type="http://schemas.ogf.org/nml/2013/05/base#hasOutboundPort">{"".join(port_group(domain, p, "out") for p in domain.ports)}
    </nml:Relation>
</nml:Topology>
"""


def nsa_document(nsa_id: str, name: str, role: str, networks: list[str], peers: list[str]) -> str:
    network_ids = "".join(f"\n    <networkId>{n}</networkId>" for n in networks)
    peers_with = "".join(f'\n    <peersWith role="RA">{p}</peersWith>' for p in peers)
    return f"""<nsa:nsa xmlns:nsa="http://schemas.ogf.org/nsi/2014/02/discovery/nsa" id="{nsa_id}" version="{VERSION}">
    <name>{name}</name>{network_ids}
    <interface>
        <type>application/vnd.ogf.nsi.cs.v2.provider+soap</type>
        <href>https://{name}.example.net/nsi/provider</href>
    </interface>
    <feature type="vnd.ogf.nsi.cs.v2.role.{role}"/>{peers_with}
</nsa:nsa>
"""


def dds_document(doc_id: str, nsa_id: str, doc_type: str, body: str) -> str:
    return f"""        <ns2:document id="{doc_id}" version="{VERSION}" expires="{EXPIRES}">
            <nsa>{nsa_id}</nsa>
            <type>{doc_type}</type>
            <content contentType="text/plain" contentTransferEncoding="8bit"><![CDATA[{body}]]></content>
        </ns2:document>
"""


def collection(domains: list[Domain], local: bool = True) -> str:
    """The aggregator's own NSA document is local, and listed with the domains' documents as a DDS does,
    so the control-plane graph can route from the aggregator to each domain. Without local, nothing is
    local: a DDS that has no nsaId of its own."""
    aggregator = dds_document(
        AGGREGATOR, AGGREGATOR, "vnd.ogf.nsi.nsa.v1+xml",
        nsa_document(AGGREGATOR, "aggregator", "aggregator", [], [d.nsa for d in domains]),
    )
    documents = aggregator + "".join(
        dds_document(d.nsa, d.nsa, "vnd.ogf.nsi.nsa.v1+xml", nsa_document(d.nsa, d.name, "uPA", [d.network], []))
        + dds_document(d.network, d.nsa, "vnd.ogf.nsi.topology.v2+xml", topology_document(d))
        for d in domains
    )
    return f"""<?xml version="1.0" encoding="UTF-8"?>
<!-- Generated by generate.py; edit that and rerun instead of editing this file. -->
<ns2:collection xmlns:ns2="http://schemas.ogf.org/nsi/2014/02/discovery/types">
    <ns2:local>
{aggregator if local else ""}    </ns2:local>
    <ns2:documents>
{documents}    </ns2:documents>
</ns2:collection>
"""


def link(a: tuple[str, str], b: tuple[str, str], vlans: str) -> tuple[Port, Port]:
    return Port(a[1], vlans, b), Port(b[1], vlans, a)


# A triangle where B cannot swap labels. A path from A into B that is pinned to one VLAN on the
# A-B link can only reach a different VLAN at b-edge by leaving B for C, swapping there, and coming
# back: the loop the uPAs refuse. C is the only domain that can swap between its two links into B.
ab, ba = link(("domain-a", "a-to-b"), ("domain-b", "b-to-a"), "1000-1099")
bc, cb = link(("domain-b", "b-to-c"), ("domain-c", "c-to-b"), "1000-1099")
ac, ca = link(("domain-a", "a-to-c"), ("domain-c", "c-to-a"), "1000-1099")
VLAN_LOOP = [
    Domain("domain-a", label_swapping=True, ports=[Port("a-edge", "1000-1099"), ab, ac]),
    Domain("domain-b", label_swapping=False, ports=[Port("b-edge", "1000-1099"), ba, bc]),
    Domain("domain-c", label_swapping=True, ports=[Port("c-edge", "1000-1099"), ca, cb]),
]

# Two links between B and C, and a domain D that only B reaches.
#   - From a VLAN on A-B to a different one at b-edge, B can only change the VLAN by going out to C on
#     one link and back on the other: a detour through different ports, the last-resort case.
#   - A path from A to D whose ERO names b-to-c and later c2-to-b leaves B and comes back on purpose.
bc2, cb2 = link(("domain-b", "b-to-c2"), ("domain-c", "c-to-b2"), "1000-1099")
bd, db = link(("domain-b", "b-to-d"), ("domain-d", "d-to-b"), "1000-1099")
TWO_LINKS = [
    Domain("domain-a", label_swapping=True, ports=[Port("a-edge", "1000-1099"), ab]),
    Domain("domain-b", label_swapping=False, ports=[Port("b-edge", "1000-1099"), ba, bc, bc2, bd]),
    Domain("domain-c", label_swapping=True, ports=[cb, cb2]),
    Domain("domain-d", label_swapping=True, ports=[Port("d-edge", "1000-1099"), db]),
]


def narrowed(domains: list[Domain], vlans: str) -> list[Domain]:
    """The same domains and links with fewer VLANs per port."""
    return [
        Domain(d.name, d.label_swapping, [Port(p.name, vlans, p.peer) for p in d.ports])
        for d in domains
    ]


# VLAN_LOOP with three VLANs per port, for ApiCharacterizationTest: every VLAN is an STP and an SDP
# in the topology API, so the full ranges make its golden files 25 MB.
API = narrowed(VLAN_LOOP, "1000,1020,1050")

# A chain of label-swapping domains with every port open to 2-4095, for WideVlanRangeTest. A request
# with a range at both ends has about 4000 STPs on each, and 16 million pairs of them.
WIDE_VLANS = "2-4095"
ab_wide, ba_wide = link(("domain-a", "a-to-b"), ("domain-b", "b-to-a"), WIDE_VLANS)
bc_wide, cb_wide = link(("domain-b", "b-to-c"), ("domain-c", "c-to-b"), WIDE_VLANS)
WIDE = [
    Domain("domain-a", label_swapping=True, ports=[Port("a-edge", WIDE_VLANS), Port("a-edge2", WIDE_VLANS), ab_wide]),
    Domain("domain-b", label_swapping=True, ports=[ba_wide, bc_wide]),
    Domain("domain-c", label_swapping=True, ports=[Port("c-edge", WIDE_VLANS), cb_wide]),
]

if __name__ == "__main__":
    (HERE / "vlan-loop.xml").write_text(collection(VLAN_LOOP))
    (HERE / "two-links.xml").write_text(collection(TWO_LINKS))
    (HERE / "api.xml").write_text(collection(API))
    (HERE / "wide.xml").write_text(collection(WIDE))
    (HERE / "api-no-local.xml").write_text(collection(API, local=False))
