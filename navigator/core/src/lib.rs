use std::{cmp::Reverse, collections::{BinaryHeap, HashMap}, fs::File, io::{self, BufReader, Read}, path::Path};
use jni::{JNIEnv, objects::{JClass, JString}, sys::jdoubleArray};

const MAX_NODES: usize = 1_000_000;
const MAX_EDGES: usize = 4_000_000;
type Point = (f64, f64);

#[derive(Clone, Copy)]
struct Edge { to: u32, cost: u32 }
struct Graph { points: Vec<(i32,i32)>, offsets: Vec<u32>, edges: Vec<Edge>, restrictions: HashMap<(u32,u32), Vec<(u32,bool)>> }

fn read_u32(r: &mut impl Read) -> io::Result<u32> {
    let mut b=[0;4]; r.read_exact(&mut b)?; Ok(u32::from_le_bytes(b))
}
fn invalid() -> io::Error { io::Error::new(io::ErrorKind::InvalidData,"Invalid offline graph") }
impl Graph {
    fn open(path: &Path) -> io::Result<Self> {
        let mut r=BufReader::new(File::open(path)?);
        let mut magic=[0;8]; r.read_exact(&mut magic)?;
        if &magic != b"CLNAV001" { return Err(invalid()); }
        let n=read_u32(&mut r)? as usize; let m=read_u32(&mut r)? as usize;
        let k=read_u32(&mut r)? as usize;
        if n==0 || n>MAX_NODES || m>MAX_EDGES || k>MAX_EDGES { return Err(invalid()); }
        let mut points=Vec::with_capacity(n);
        for _ in 0..n {
            let lat=read_u32(&mut r)? as i32; let lon=read_u32(&mut r)? as i32;
            if lat.abs_diff(0)>900_000_000 || lon.abs_diff(0)>1_800_000_000 { return Err(invalid()); }
            points.push((lat,lon));
        }
        let mut offsets=Vec::with_capacity(n+1);
        for i in 0..=n {
            let o=read_u32(&mut r)?;
            if o as usize>m || (i==0 && o!=0) || offsets.last().is_some_and(|p| *p>o) { return Err(invalid()); }
            offsets.push(o);
        }
        if offsets[n] as usize != m { return Err(invalid()); }
        let mut edges=Vec::with_capacity(m);
        for _ in 0..m {
            let to=read_u32(&mut r)?; let cost=read_u32(&mut r)?;
            if to as usize>=n || cost==0 { return Err(invalid()); }
            edges.push(Edge{to,cost});
        }
        let mut restrictions: HashMap<(u32,u32),Vec<(u32,bool)>>=HashMap::new();
        for _ in 0..k {
            let a=read_u32(&mut r)?; let b=read_u32(&mut r)?; let c=read_u32(&mut r)?; let only=read_u32(&mut r)?;
            if [a,b,c].iter().any(|v| *v as usize>=n) || only>1 { return Err(invalid()); }
            restrictions.entry((a,b)).or_default().push((c,only==1));
        }
        Ok(Self{points,offsets,edges,restrictions})
    }
    fn point(&self, n:u32)->Point { let (a,b)=self.points[n as usize]; (a as f64/1e7,b as f64/1e7) }
    fn nearest(&self, p:Point)->Option<u32> {
        let mut best=(f64::INFINITY,0);
        for i in 0..self.points.len() as u32 {
            let d=distance(p,self.point(i));
            if d<best.0 { best=(d,i); }
        }
        (best.0<=600.0).then_some(best.1)
    }
    fn route(&self, start:u32, goal:u32)->Option<Vec<u32>> {
        search(self, start, goal)
    }
}
fn distance(a:Point,b:Point)->f64 {
    let dlat=(b.0-a.0).to_radians(); let dlon=(b.1-a.1).to_radians();
    let h=(dlat/2.).sin().powi(2)+a.0.to_radians().cos()*b.0.to_radians().cos()*(dlon/2.).sin().powi(2);
    12_742_000.0*h.clamp(0.,1.).sqrt().asin()
}
// Sparse edge-state Dijkstra: restrictions depend on the incoming road segment.
fn search(g:&Graph,start:u32,goal:u32)->Option<Vec<u32>> {
    let initial=(u32::MAX,start);
    let mut scores=HashMap::from([(initial,0u64)]);
    let mut parents=HashMap::new();
    let mut queue=BinaryHeap::from([(Reverse(0u64),initial)]);
    while let Some((Reverse(cost),state))=queue.pop() {
        if scores.get(&state)!=Some(&cost) { continue; }
        let (prev,node)=state;
        if node==goal {
            let mut path=vec![node]; let mut cur=state;
            while let Some(parent)=parents.get(&cur).copied() { cur=parent; path.push(cur.1); }
            path.reverse(); return Some(path);
        }
        let i=node as usize;
        for edge in &g.edges[g.offsets[i] as usize..g.offsets[i+1] as usize] {
            if let Some(rules)=g.restrictions.get(&(prev,node)) {
                if rules.iter().any(|(x,only)| !only && *x==edge.to) { continue; }
                if rules.iter().any(|(_,only)| *only) && !rules.iter().any(|(x,only)| *only && *x==edge.to) { continue; }
            }
            let next=(node,edge.to); let next_cost=cost+edge.cost as u64;
            if scores.get(&next).is_some_and(|x| *x<=next_cost) { continue; }
            if scores.len()>=500_000 { return None; }
            scores.insert(next,next_cost); parents.insert(next,state); queue.push((Reverse(next_cost),next));
        }
    }
    None
}

#[no_mangle]
pub extern "system" fn Java_dev_carlink_launcher_NavigatorNative_route(
    mut env: JNIEnv, _class: JClass, file:JString, start_lat:f64,start_lon:f64,end_lat:f64,end_lon:f64
)->jdoubleArray {
    let result=(||->Option<Vec<f64>> {
        if ![start_lat,start_lon,end_lat,end_lon].iter().all(|v| v.is_finite()) { return None; }
        let path: String=env.get_string(&file).ok()?.into();
        let graph=Graph::open(Path::new(&path)).ok()?;
        let start=graph.nearest((start_lat,start_lon))?;
        let goal=graph.nearest((end_lat,end_lon))?;
        let route=graph.route(start,goal)?;
        Some(route.into_iter().flat_map(|n| { let p=graph.point(n); [p.0,p.1] }).collect())
    })().unwrap_or_default();
    match env.new_double_array(result.len() as i32) {
        Ok(array) if env.set_double_array_region(&array,0,&result).is_ok()=>array.into_raw(),
        _=>std::ptr::null_mut(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn one_way_and_restriction() {
        let mut g=Graph{points:vec![(0,0);4],offsets:vec![0,1,3,4,4],
            edges:vec![Edge{to:1,cost:1},Edge{to:2,cost:1},Edge{to:3,cost:2},Edge{to:3,cost:1}],restrictions:HashMap::new()};
        assert_eq!(g.route(0,2),Some(vec![0,1,2]));
        assert_eq!(g.route(3,0),None);
        g.restrictions.insert((0,1),vec![(2,false)]);
        assert_eq!(g.route(0,3),Some(vec![0,1,3]));
        assert_eq!(g.route(0,2),None);
    }
}
