// 用模拟摄像头验证扫码暂停、继续和关闭，不向实际台账写入数据。
const assert=require('node:assert/strict');
const fs=require('node:fs');
const vm=require('node:vm');
const source=fs.readFileSync('templates/index.html','utf8').match(/<script>([\s\S]*?)<\/script>/)[1];
const settle=()=>new Promise(resolve=>setImmediate(resolve));

function setup({secure=true,deny=false,pending=false}={}){
  const nodes=new Map(), calls=[];let stopped=0, decodeCount=0, selectedTable='X1.xlsx';
  function element(){return {value:'',hidden:false,disabled:false,textContent:'',className:'',files:[],
    append(){},replaceChildren(){},click(){},getContext(){return {drawImage(){}}},
    toBlob(callback){callback(new Blob(['模拟画面'],{type:'image/jpeg'}));},
    videoWidth:1920,videoHeight:1080,readyState:4,play:async()=>{}};}
  const stream={getTracks:()=>[{stop:()=>stopped++}]};
  const response=(data,status=200)=>({ok:status<400,status,json:async()=>data});
  const context=vm.createContext({
    document:{hidden:false,getElementById(id){if(!nodes.has(id)){const node=element();if(id==='targetName')node.textContent=selectedTable;nodes.set(id,node);}return nodes.get(id);},createElement:element,addEventListener(){}},
    navigator:{userAgent:'Android',mediaDevices:{async getUserMedia(options){calls.push({camera:options});if(deny)throw Object.assign(new Error(),{name:'NotAllowedError'});return stream;}}},
    window:{isSecureContext:secure,addEventListener(){}},history:{replaceState(){}},
    FormData,Blob,AbortController,console,setInterval(){},setTimeout(){return 1;},clearTimeout(){},
    async fetch(url,options){
      calls.push({url,options});
      if(url==='/api/status')return response({current_file:selectedTable,tables:['X1.xlsx','L4P.xlsx'],records:[],count:0,sync:{message:'已同步'},placement:{mode:'beds',remaining:2,next:{room:'601',bed:'1',row:2,key:'slot1'}}});
      if(url==='/api/tables/select'){selectedTable=JSON.parse(options.body).name;return response({current_file:selectedTable,message:'已切换'});}
      if(url==='/api/decode'){
        decodeCount++;
        if(pending)return new Promise((_resolve,reject)=>options.signal.addEventListener('abort',()=>reject(Object.assign(new Error(),{name:'AbortError'}))));
        return response({results:[{raw:'00001234',device_id:'00001234'}]});
      }
      if(url==='/api/records')return response({message:'已登记',sync:{message:'已同步'}},201);
      throw Error('未知请求');
    }
  });
  vm.runInContext(source,context);
  return {context,nodes,calls,run:code=>vm.runInContext(code,context),stopped:()=>stopped,decodeCount:()=>decodeCount};
}

(async()=>{
  const current=setup();await settle();
  await current.run('startCamera()');await settle();
  assert.equal(current.nodes.get('device').value,'00001234');
  assert.equal(current.nodes.get('raw').value,'00001234');
  assert.equal(current.calls.filter(c=>c.url==='/api/records').length,0,'识别成功不能自动登记');
  assert.equal(current.calls.find(c=>c.camera).camera.video.facingMode.ideal,'environment');
  const before=current.decodeCount();await current.run('scanFrame(camera.version)');
  assert.equal(current.decodeCount(),before,'有待确认 ID 时必须暂停扫码');
  await current.nodes.get('entry').onsubmit({preventDefault(){}});await settle();
  assert.equal(current.calls.filter(c=>c.url==='/api/records').length,1);
  assert.equal(JSON.parse(current.calls.find(c=>c.url==='/api/records').options.body).target_file,'X1.xlsx');
  assert.equal(current.nodes.get('device').value,'');
  await current.run('scanFrame(camera.version)');await settle();
  assert.equal(current.nodes.get('device').value,'','刚登记过的同一码不能立即再次选中');
  assert.match(current.nodes.get('cameraHint').textContent,/刚刚登记过/);
  current.run('stopCamera()');assert.equal(current.stopped(),1);assert.equal(current.nodes.get('cameraPanel').hidden,true);

  const insecure=setup({secure:false});await settle();await insecure.run('startCamera()');
  assert.equal(insecure.calls.filter(c=>c.camera).length,0);
  assert.match(insecure.nodes.get('message').textContent,/127\.0\.0\.1/);

  const denied=setup({deny:true});await settle();await denied.run('startCamera()');
  assert.match(denied.nodes.get('message').textContent,/权限未开启/);
  assert.equal(denied.nodes.get('startCamera').disabled,false);

  const pending=setup({pending:true});await settle();await pending.run('startCamera()');await settle();
  assert.equal(pending.decodeCount(),1);pending.run('stopCamera()');await settle();
  assert.equal(pending.stopped(),1);assert.equal(pending.nodes.get('device').value,'');

  const switching=setup();await settle();await switching.run('startCamera()');await settle();
  assert.equal(switching.nodes.get('device').value,'00001234');
  switching.context.window.confirm=()=>false;
  switching.nodes.get('tableSelect').value='L4P.xlsx';await switching.nodes.get('tableSelect').onchange();
  assert.equal(switching.nodes.get('device').value,'00001234');
  assert.equal(switching.calls.filter(c=>c.url==='/api/tables/select').length,0);
  switching.context.window.confirm=()=>true;
  switching.nodes.get('tableSelect').value='L4P.xlsx';await switching.nodes.get('tableSelect').onchange();await settle();
  assert.equal(switching.nodes.get('device').value,'');assert.equal(switching.nodes.get('raw').value,'');
  assert.equal(switching.stopped(),0,'切表应保留摄像头');assert.equal(switching.nodes.get('cameraPanel').hidden,false);
  assert.equal(switching.nodes.get('targetName').textContent,'L4P.xlsx');
  assert.equal(switching.calls.filter(c=>c.url==='/api/records').length,0);

  const polling=setup();await settle();const originalFetch=polling.context.fetch;
  let releaseStatus, hold=true;
  polling.context.fetch=async(...args)=>{
    const response=await originalFetch(...args);
    if(args[0]==='/api/status'&&hold){hold=false;await new Promise(resolve=>{releaseStatus=resolve;});}
    return response;
  };
  polling.nodes.get('tableSelect').onpointerdown();
  let selectWrites=0,selectValue=polling.nodes.get('tableSelect').value;
  Object.defineProperty(polling.nodes.get('tableSelect'),'value',{get:()=>selectValue,set:value=>{selectWrites++;selectValue=value;},configurable:true});
  const request=polling.run('refresh()');await settle();
  assert.equal(polling.nodes.get('tableSelect').disabled,false,'后台刷新不能禁用选表，避免系统弹窗自动关闭');
  releaseStatus();await request;
  assert.equal(selectWrites,0,'选择弹窗打开时，后台刷新不能重置选中项');

  const race=setup();await settle();const raceFetch=race.context.fetch;
  let releaseOldStatus, holdOld=true;
  race.context.fetch=async(...args)=>{
    const response=await raceFetch(...args);
    if(args[0]==='/api/status'&&holdOld){holdOld=false;await new Promise(resolve=>{releaseOldStatus=resolve;});}
    return response;
  };
  const oldRequest=race.run('refresh()');await settle();
  race.nodes.get('tableSelect').value='L4P.xlsx';await race.nodes.get('tableSelect').onchange();
  releaseOldStatus();await oldRequest;await settle();
  assert.equal(race.nodes.get('targetName').textContent,'L4P.xlsx','旧轮询响应不能把页面切回旧表');
  assert.equal(race.nodes.get('tableSelect').disabled,false);
  console.log('扫码交互测试通过：切表保留画面、取消旧识别、轮询不关闭选表弹窗、旧响应不回切表格。');
})().catch(error=>{console.error(error);process.exitCode=1;});
