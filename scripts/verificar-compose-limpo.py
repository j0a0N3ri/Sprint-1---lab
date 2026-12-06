"""Verifica Compose com volumes novos em projeto e portas isolados; preserva o banco principal."""
from pathlib import Path
from datetime import datetime
from zoneinfo import ZoneInfo
import subprocess,os,json,time,tempfile
from urllib.request import urlopen,Request
r=Path(__file__).resolve().parents[1];env=dict(os.environ,SNS_TOPIC_ARN='',**{f'FALHA_2PC_{i}':'' for i in range(3)})
temporario=tempfile.TemporaryDirectory(prefix='iceibank-checklist-')
override=Path(temporario.name)/'compose.yml'
override.write_text('services:\n  agencia-0:\n    ports: !override ["14000:4000"]\n  agencia-1:\n    ports: !override ["14001:4001"]\n  agencia-2:\n    ports: !override ["14002:4002"]\nnetworks:\n  default:\n    name: iceibank-checklist-rede\n')
base=['docker','compose','-p','iceibank-checklist','-f','docker-compose.yml','-f',str(override)]
def comp(*args):return subprocess.check_output(base+list(args),cwd=r,env=env,text=True,stderr=subprocess.STDOUT)
def req(i,rota,corpo=None,token=None):
 h={'Content-Type':'application/json'}
 if token:h['Authorization']='Bearer '+token
 with urlopen(Request(f'http://localhost:{14000+i}'+rota,data=json.dumps(corpo).encode() if corpo is not None else None,headers=h),timeout=25) as res:return res.status,json.load(res)
s={'inicio':datetime.now(ZoneInfo('America/Sao_Paulo')).isoformat(timespec='seconds'),'projeto':'iceibank-checklist','portas':[14000,14001,14002]}
assert not comp('ps','-a','-q').strip(),'Projeto de teste ja existente; nao sobrescrever'
assert not subprocess.check_output(['docker','volume','ls','--filter','label=com.docker.compose.project=iceibank-checklist','--quiet'],text=True).strip(),'Volumes de teste ja existentes; nao reutilizar'
try:
 s['compose_up']=comp('up','-d','--build','--wait')
 for _ in range(30):
  if [req(i,'/bully/lider')[1]['liderAtual'] for i in range(3)]==[2,2,2]:break
  time.sleep(1)
 s['agencias_sem_contas']=[req(i,'/saude')[1] for i in range(3)]
 a=req(0,'/auth/login',{'login':'ana','senha':'senha123'})[1]['token'];b=req(1,'/auth/login',{'login':'bruno','senha':'senha123'})[1]['token']
 assert req(0,'/contas',{'id':0,'nomeAluno':'Base limpa','saldoInicial':100},a)[0]==201
 assert req(1,'/contas',{'id':1,'nomeAluno':'Base limpa','saldoInicial':0},b)[0]==201
 status,res=req(0,'/transferencias',{'idOrigem':0,'idDestino':1,'valor':25},a)
 assert status==200 and res['resultado']=='COMMIT';s['transferencia']={'http':status,'resposta':res}
 saldos=[req(0,'/contas/0',token=a)[1],req(1,'/contas/1',token=b)[1]]
 assert [c['saldo'] for c in saldos]==[75,25] and all(c['reservado']==0 for c in saldos)
 s['saldos']=saldos
 s['restart']=comp('restart','agencia-0')
 for _ in range(60):
  try:
   saldo=req(0,'/contas/0',token=a)[1]
   if saldo['saldo']==75:break
  except Exception:pass
  time.sleep(1)
 else:raise RuntimeError('Persistencia nao confirmada')
 s['saldo_apos_reinicio']=saldo;s['sucesso']=True
finally:
 # Remove somente os containers/volumes criados por este ensaio isolado.
 s['limpeza']=comp('down','-v')
 temporario.cleanup()
 (r/'evidencias/sprint4/checklist-compose-limpo.json').write_text(json.dumps(s,ensure_ascii=False,indent=2)+'\n')
print('Compose do zero, transferencia e persistencia: passaram; projeto isolado removido.')
