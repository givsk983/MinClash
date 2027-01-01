"""Run the real UID selection branch without Android or network access."""
from pathlib import Path
from tempfile import TemporaryDirectory
import subprocess
import os
import sys

root = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(root))
from build_rust_core import source_tree  # noqa: E402

tun = source_tree() / "crates/meow-listener/src/tun"
source = (tun / "private_dns.rs").read_text(encoding="utf8")
route = source[source.index("pub(super) fn route("):source.index("pub(super) async fn answer(")]
scope = (tun / "dns_scope.rs").read_text(encoding="utf8")
program = """
use std::collections::HashMap;
enum TunnelMode { Rule, Global }
struct Tunnel { private_apps:Option<Vec<String>>, rule:bool }
impl Tunnel {
    fn resolver(&self) -> &Self { self }
    fn mode(&self) -> TunnelMode { if self.rule { TunnelMode::Rule } else { TunnelMode::Global } }
}
mod android_owner {
    pub fn package_name(uid:u32) -> Option<String> {
        (uid==10003).then(|| "test.private".into())
    }
}
mod private {
    use super::*;
    type Path=Option<u8>;
    fn selected_node(_: &Tunnel)->Path { Some(1) }
    mod scope { SCOPE }
    mod meow_common {
        pub mod minclash_protection {
            use super::super::*;
            pub struct Policy { pub apps:HashMap<u32,String> }
            pub fn policy()->Policy {
                let mut apps=HashMap::from([(10002,"Other".to_owned())]);
                if std::env::args().len()>1 { apps.insert(10001,scope::OUTLET.into()); }
                Policy { apps }
            }
        }
    }
    ROUTE
}
fn main() {
    let protection=std::env::args().len()>1;
    let mut t=Tunnel {private_apps:None,rule:true};
    assert_eq!(private::route(&t,None),None);
    t.private_apps=Some(vec!["test.private".into()]);
    assert_eq!(private::route(&t,None),protection.then_some(None));
    assert_eq!(private::route(&t,Some(10001)),protection.then_some(Some(1)));
    assert_eq!(private::route(&t,Some(10002)),None);
    assert_eq!(private::route(&t,Some(10003)),Some(Some(1)));
    assert_eq!(private::route(&t,Some(10004)),None);
    t.rule=false;
    assert_eq!(private::route(&t,Some(10003)),None);
}
""".replace("SCOPE",scope).replace("ROUTE",route)
with TemporaryDirectory() as tmp:
    path = Path(tmp) / "scope.rs"
    path.write_text(program, encoding="utf8")
    exe = path.with_suffix(".exe" if os.name=="nt" else "")
    subprocess.run(["rustc", "--edition=2024", path, "-o", exe], check=True)
    subprocess.run([exe], check=True)
    subprocess.run([exe, "protected"], check=True)
print("PASS: ordinary, unknown, explicitly protected and package-scoped DNS")
