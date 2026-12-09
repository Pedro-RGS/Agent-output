#include "../param.h"
#include "../user.h"
#include "../systm.h"
#include "../proc.h"
#include "../text.h"
#include "../inode.h"
#include "../seg.h"

/* Endereços físicos dos registradores de relógio de tempo real no PDP-11 (Unibus) */
#define CLOCK1 0177546  /* Endereço octal do KW11-L (Relógio de linha de energia) */
#define CLOCK2 0172540  /* Endereço octal do KW11-P (Relógio de alta precisão) */

/* 
 * Código de máquina em octal para o primeiro processo de usuário (/etc/init).
 * Este bootstrap em linguagem de montagem invoca a chamada de sistema 'exec' 
 * para carregar e rodar o arquivo "/etc/init".
 */
int icode[]
{
  0104413,  /* sys exec; /etc/init; initp */
  0000014,  /* Deslocamento para a string "/etc/init" */
  0000010,  /* Deslocamento para os argumentos */
  0000777,  /* Instrução BR (branch/desvio) em loop caso falhe */
  0000014,  /* Endereço do caminho */
  0000000,  /* Ponteiro de argumento NULO */
  0062457,  /* String ASCII codificada em bytes: "/e" "tc" "/i" "ni" "t\0" */
  0061564,
  0064457,
  0064556,
  0000164,
};

/*
 * Função principal de inicialização do núcleo UNIX (bootstrapping).
 * É executada na inicialização do sistema para sondar a memória, 
 * inicializar filas de E/S, tabelas de inodes e criar o processo 0 e 1.
 */
main()
{
  extern schar;
  register i, *p;

  updlock = 0;             /* Libera o bloqueio de atualização do sistema de arquivos */
  i = *ka6 + USIZE;       /* Inicia a busca de RAM logo após a área 'u' do kernel */

  /* Configura o registrador de protótipo de descrição da MMU (UISD0) para RW e tamanho completo */
  UISD->r[0] = 077406;

  /* 
   * Sondagem de memória física disponível:
   * Varre os blocos de memória até encontrar uma falha de memória (page fault / bus error).
   */
  for(;;) {
    UISA->r[0] = i;        /* Aponta o segmento 0 da MMU para o bloco físico 'i' */
    if(fuibyte(0) < 0)    /* Tenta ler um byte do espaço de usuário */
      break;               /* Se retornar erro, atingiu o fim da RAM física */
    clearseg(i);          /* Zera o bloco de memória recém-detectado */
    maxmem++;              /* Incrementa a contagem de memória física disponível */
    mfree(coremap, 1, i);  /* Libera o bloco de 64 palavras para o mapa de memória principal */
    i++;
  }

  /* Se a CPU for um PDP-11/70, inicializa os registradores do Unibus Map */
  if(cputype == 70)
  for(i=0; i<62; i+=2) {
    UBMAP->r[i] = i<<12;
    UBMAP->r[i+1] = 0;
  }

  /* Exibe a quantidade total de memória detectada (convertida para Kwords/Kbytes) */
  printf("mem = %l\n", maxmem*5/16);
  maxmem = min(maxmem, MAXMEM);

  /* Configura o mapa de memória de troca (swap) */
  mfree(swapmap, nswap, swplo);

  /* Configura o segmento de pilha do Kernel */
  UISA->r[7] = ka6[1];
  UISD->r[7] = 077406;

  /* Detecção e inicialização do relógio de sistema (KW11) */
  lks = CLOCK1;
  if(fuiword(lks) == -1) {
    lks = CLOCK2;
    if(fuiword(lks) == -1)
      panic("no clock");   /* Interrompe o sistema se nenhum relógio for detectado */
  }

  /* Configuração do Processo 0 (Processo de agendamento / Swapper) */
  proc[0].p_addr = *ka6;
  proc[0].p_size = USIZE;
  proc[0].p_stat = SRUN;
  proc[0].p_flag |= SLOAD|SSYS;
  u.u_procp = &proc[0];
  *lks = 0115;             /* Ativa as interrupções do relógio */

  /* Inicialização dos subsistemas de kernel */
  cinit();                 /* Inicializa filas de caracteres (clist / ttys) */
  binit();                 /* Inicializa o buffer cache de blocos de disco */
  iinit();                 /* Inicializa a tabela de inodes e carrega superbloco */

  /* Carrega o diretório raiz (root /) no inode 2 (ROOTINO) */
  rootdir = iget(rootdev, ROOTINO);
  rootdir->i_flag &= ~ILOCK;
  u.u_cdir = iget(rootdev, ROOTINO);
  u.u_cdir->i_flag &= ~ILOCK;

  /* 
   * Cria o Processo 1 (/etc/init):
   * newproc() duplica o processo 0. No filho (Processo 1), newproc() retorna verdadeiro (1).
   */
  if(newproc()) {
    expand(USIZE+1);                 /* Expande o tamanho do processo para conter a pilha/icode */
    estabur(0, 1, 0, 0);             /* Configura os registradores de mapa de memória (MMU) */
    copyout(icode, 0, sizeof icode); /* Copia o código 'icode' para a memória do usuário */
    return;                          /* Retorna para o espaço do usuário (inicia /etc/init) */
  }

  /* O Processo 0 entra no loop infinito do escalonador de processos */
  sched();
}

/*
 * sureg(): Carrega os registradores de hardware da MMU (UISA e UISD) 
 * com base no mapa de memória do processo atual guardado na estrutura 'u'.
 */
sureg()
{
  register *up, *rp, a;

  a = u.u_procp->p_addr;
  up = &u.u_uisa[16];
  rp = &UISA->r[16];

  /* O PDP-11/40 possui apenas 8 registradores de instrução/dados (sem espaço I/D separado) */
  if(cputype == 40) {
    up -= 8;
    rp -= 8;
  }

  /* Copia os endereços de base de memória (UISA) ajustados pelo endereço do processo */
  while(rp > &UISA->r[0])
    *--rp = *--up + a;

  /* Ajuste para código compartilhado (Pure Text Segment) se houver */
  if((up=u.u_procp->p_textp) != NULL)
    a -= up->x_caddr;

  up = &u.u_uisd[16];
  rp = &UISD->r[16];
  if(cputype == 40) {
    up -= 8;
    rp -= 8;
  }

  /* Copia os descriptores de segmento/tamanho (UISD) */
  while(rp > &UISD->r[0]) {
    *--rp = *--up;
    if((*rp & W0) == 0)
      rp[(UISA-UISD)/2] -= a;
  }
}

/*
 * estabur(): Estabelece a atribuição de registradores de usuário (User Address Registers).
 * Calcula os limites e permissões dos segmentos de Texto (nt), Dados (nd) e Pilha (ns).
 * 
 * Parâmetros:
 *  - nt: número de blocos (64 palavras cada) para o segmento de Texto (Text)
 *  - nd: número de blocos para o segmento de Dados (Data)
 *  - ns: número de blocos para o segmento de Pilha (Stack)
 *  - sep: flag (1 = Instrução e Dados separados / I&D space; 0 = Compartilhado)
 */
estabur(nt, nd, ns, sep)
{
  register a, *ap, *dp;

  /* Validação de limites da MMU */
  if(sep) {
    if(cputype == 40)
      goto err;  /* PDP-11/40 não suporta separação I&D */
    if(nseg(nt) > 8 || nseg(nd)+nseg(ns) > 8)
      goto err;  /* Máximo de 8 segmentos por espaço */
  } else
    if(nseg(nt)+nseg(nd)+nseg(ns) > 8)
      goto err;  /* No modo normal, texto + dados + pilha devem caber em 8 segmentos */

  /* Verifica se a memória total requerida excede a RAM disponível */
  if(nt+nd+ns+USIZE > maxmem)
    goto err;

  a = 0;
  ap = &u.u_uisa[0];
  dp = &u.u_uisd[0];

  /* 1. Mapeamento do segmento de Texto (Apenas Leitura / Read-Only) */
  while(nt >= 128) {
    *dp++ = (127<<8) | RO;  /* Segmento cheio de 4K palavras, Apenas Leitura */
    *ap++ = a;
    a += 128;
    nt -= 128;
  }
  if(nt) {
    *dp++ = ((nt-1)<<8) | RO; /* Fragmento final do segmento de Texto */
    *ap++ = a;
  }

  /* Limpa registradores não utilizados no espaço I caso esteja usando I&D separado */
  if(sep)
  while(ap < &u.u_uisa[8]) {
    *ap++ = 0;
    *dp++ = 0;
  }

  /* 2. Mapeamento do segmento de Dados (Leitura e Escrita / Read-Write) */
  a = USIZE;
  while(nd >= 128