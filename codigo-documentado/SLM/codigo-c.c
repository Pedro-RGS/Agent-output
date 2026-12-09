// Arquivo principal do sistema (main entry point)
#include "../param.h"  // Parâmetros gerais do sistema
#include "../user.h"   // Estruturas e funções relacionadas ao usuário/processos de usuário
#include "../systm.h"  // Funções de sistema globais
#include "../proc.h"   // Estruturas e funções de processamento (Process)
#include "../text.h"   // Utilitários de texto/formatação
#include "../inode.h"  // Informações de Inodo (estrutura de arquivo no disco)
#include "../seg.h"    // Funções relacionadas a segmentação de memória
#define CLOCK1 0177546 // Valor de clock ou identificador de hardware 1
#define CLOCK2 0172540 // Valor de clock ou identificador de hardware 2

// Tabela de códigos/identificadores (talvez para inicialização ou mapeamento)
int icode[]
{
  0104413,
  0000014,
  0000010,
  0000777,
  0000014,
  0000000,
  0062457,
  0061564,
  0064457,
  0064556,
  0000164,
};

// Função principal de inicialização do sistema (main)
main()
{
  extern schar; // Declaração externa para 'schar' (tipo de dado char?)
  register i, *p;

  updlock = 0; // Inicializa o lock de atualização (update lock) como zero.
  i = *ka6 + USIZE; // Define 'i' a partir do endereço base e tamanho do usuário/espaço.
  UISD->r[0] = 077406; // Configura permissões iniciais para o segmento de dados do usuário (User Data Segment).

  // Loop principal de inicialização da memória física/virtual
  for(;;) {
    UISA->r[0] = i;     // Atribui 'i' ao primeiro registro do UISA (User ISA - Instruction Address)
    if(fuibyte(0) < 0)  // Verifica se há mais bytes válidos para processar.
      break;            // Sai do loop se não houver mais bytes/páginas.

    clearseg(i); // Limpa o segmento na posição 'i'.
    maxmem++;    // Incrementa o contador de memória máxima mapeada.
    mfree(coremap, 1, i); // Libera ou marca a região coremap até 'i' como disponível/usada.
    i++;         // Avança para a próxima região.
  }

  // Tratamento específico se o tipo de CPU for 70 (CPU type 70)
  if(cputype == 70)
  for(i=0; i<62; i+=2) {
    UBMAP->r[i] = i<<12; // Mapeia endereços na tabela UBMAP.
    UBMAP->r[i+1] = 0;
  }

  // Imprime o tamanho da memória mapeada em KiB (aproximadamente)
  printf("mem = %l\n", maxmem*5/16);
  maxmem = min(maxmem, MAXMEM); // Limita o máximo de memória a MAXMEM.
  mfree(swapmap, nswap, swplo); // Libera ou zera o espaço de swapmap.

  // Configurações adicionais para segmentos do usuário (User Segment)
  UISA->r[7] = ka6[1];
  UISD->r[7] = 077406;
  lks = CLOCK1; // Inicializa o ponteiro de clock/registro.

  // Verifica qual valor de clock é válido e usa ele:
  if(fuiword(lks) == -1) {
    lks = CLOCK2; // Se CLOCK1 falhar, tenta CLOCK2.
    if(fuiword(lks) == -1)
      panic("no clock"); // Se ambos falharem, entra em pânico (fatal error).
  }

  // Configura o primeiro processo (Process 0)
  proc[0].p_addr = *ka6;    // Endereço físico do process 0.
  proc[0].p_size = USIZE;   // Tamanho do espaço de usuário.
  proc[0].p_stat = SRUN;    // Status inicial do processo (Sistema em execução).
  proc[0].p_flag |= SLOAD|SSYS; // Flags iniciais: Carregado no disco e Serviço Sistema.
  u.u_procp = &proc[0];     // Aponta a estrutura principal de processos para o proc[0].

  *lks = 0115; // Inicializa algum registro do sistema (talvez um ponteiro ou valor inicial).

  // Funções essenciais de inicialização
  cinit(); // Inicializa componentes do núcleo (Core Initialization).
  binit(); // Inicializa componentes base.
  iinit(); // Inicializa o sistema de Inodos/Arquivos.

  // Configuração do diretório raiz do sistema
  rootdir = iget(rootdev, ROOTINO); // Obtém o inodo do dispositivo root (rootdev).
  rootdir->i_flag &= ~ILOCK; // Remove o lock de inodo para que possa ser modificado.

  u.u_cdir = iget(rootdev, ROOTINO); // Define o diretório de trabalho atual como raiz.
  u.u_cdir->i_flag &= ~ILOCK;

  // Inicializa e expande a área de memória para os processos
  if(newproc()) {
    expand(USIZE+1);   // Expande o espaço de endereçamento do usuário.
    estabur(0, 1, 0, 0); // Estabelece o mapa base dos segmentos (UISA, UISD, etc.).
    copyout(icode, 0, sizeof icode); // Copia a tabela 'icode' para alguma área de memória.
    return; // Retorna se tudo deu certo na inicialização.
  }

  // Chama o scheduler ou função principal de execução (se newproc falhar?)
  sched();
}

// Função sureg: Garante que todos os registradores e segmentos estejam configurados corretamente.
sureg()
{
  register *up, *rp, a; // Registradores auxiliares para ponteiros.

  a = u.u_procp->p_addr; // Endereço base do processador.
  up = &u.u_uisa[16];    // Ponteiro para o 17º elemento de UISA (índice 16).
  rp = &UISA->r[16];     // Ponteiro para o 17º elemento de UISA.

  // Ajuste de ponteiros dependendo da arquitetura da CPU (40 bits vs 32/64 bits)
  if(cputype == 40) {
    up -= 8; // Move os ponteiros 8 bytes para trás se for uma CPU de 40 bits.
    rp -= 8;
  }

  // Configura endereços no UISA (Instruction Address Segment)
  while(rp > &UISA->r[0]) {
    *--rp = *--up + a; // Atualiza o registro com o endereço base 'a' somado ao valor.
  }

  // Ajuste de ponteiros para o segmento de dados do usuário (User Data Segment)
  if((up=u.u_procp->p_textp) != NULL)
    a -= up->x_caddr; // Ajusta 'a' com base no endereço de texto se disponível.

  up = &u.u_uisd[16]; // Volta para o segmento de dados do usuário (UISD).
  rp = &UISD->r[16];

  if(cputype == 40) {
    up -= 8;
    rp -= 8;
  }

  // Configura endereços no UISD
  while(rp > &UISD->r[0]) {
    *--rp = *--up; // Copia o valor do registro.
    if((*rp & W0) == 0) // Verifica alguma flag de escrita/escopo (W0).
      rp[(UISA-UISD)/2] -= a; // Ajusta endereços baseados na diferença entre segmentos UISA e UISD.
  }
}

// Função estabur: Estabelece ou mapeia o espaço de memória segmentado do usuário.
estabur(nt, nd, ns, sep)
{
  register a, *ap, *dp; // Registradores auxiliares para endereços/ponteiros.

  // Verifica se há separação (sep flag)
  if(sep) {
    if(cputype == 40)
      goto err; // Erro em arquitetura 40 bits sem separação.
    // Limita o número de segmentos mapeáveis para evitar estouro de buffer/registrador.
    if(nseg(nt) > 8 || nseg(nd)+nseg(ns) > 8)
      goto err;
  } else // Sem separação (separação implícita)
    if(nseg(nt)+nseg(nd)+nseg(ns) > 8)
      goto err;

  // Verifica se o tamanho total excede a memória máxima disponível.
  if(nt+nd+ns+USIZE > maxmem)
    goto err;

  a = 0; // Inicializa o endereço base 'a'.
  ap = &u.u_uisa[0]; // Ponteiro inicial para UISA.
  dp = &u.u_uisd[0]; // Ponteiro inicial para UISD.

  // Mapeia a seção de instruções (Text Segment - nt)
  while(nt >= 128) {
    *dp++ = (127<<8) | RO; // Define o segmento como Somente Leitura (Read-Only).
    *ap++ = a;           // Registra o endereço.
    a += 128;
    nt -= 128;
  }
  if(nt) {
    *dp++ = ((nt-1)<<8) | RO; // Segmento restante.
    *ap++ = a;
  }

  // Preenche o espaço intermediário se houver separação (sep).
  if(sep)
  while(ap < &u.u_uisa[8]) {
    *ap++ = 0;
    *dp++ = 0;
  }

  a = USIZE; // Reinicia o endereço base após a seção de instruções (End of Text).

  // Mapeia a seção de dados (Data Segment - nd)
  while(nd >= 128) {
    *dp++ = (127<<8) | RW; // Define o segmento como Leitura/Escrita (Read-Write).
    *ap++ = a;
    a += 128;
    nd -= 128;
  }
  if(nd) {
    *dp++ = ((nd-1)<<8) | RW; // Segmento restante.
    *ap++ = a;
    a += nd;
  }

  // Preenche o espaço intermediário se houver separação (sep).
  while(ap < &u.u_uisa[8]) {
    *dp++ = 0;
    *ap++ = 0;
  }

  // Segmento de pilha/outro (Stack/Other Segment - ns)
  if(sep)
  while(ap < &u.u_uisa[16]) {
    *dp++ = 0;
    *ap++ = 0;
  }

  a += ns; // Ajusta o endereço base para a seção final.
  // Mapeia a última seção (ns) de forma decrescente em endereçamento/lógica, mas crescente no ponteiro 'dp'.
  while(ns >= 128) {
    a -= 128;
    ns -= 128;
    *--dp = (127<<8) | RW; // Define o segmento como Leitura/Escrita.
    *--ap = a;
  }
  if(ns) {
    *--dp = ((128-ns)<<8) | RW | ED; // Flag extra 'ED' para finalização?
    *--ap = a-128;
  }

  // Caso sem separação (bloco contínuo de segmentos).
  if(!sep) {
    // Copia os endereços e permissões sequencialmente UISA -> UISD.
    ap = &u.u_uisa[0];
    dp = &u.u_uisd[8]; // Inicia o preenchimento do segmento de dados em um ponto mais avançado (índice 8).
    while(ap < &u.u_uisa[8])
      *dp++ = *ap++;

    ap = &u.u_uisd[0];
    dp = &u.u_uisd[8]; // Continua o preenchimento do segmento de dados.
    while(ap < &u.u_uisd[8])
      *dp++ = *ap++;
  }

  sureg(); // Chama sureg para finalizar a configuração dos registradores.
  return(0); // Sucesso.

err:
  // Bloco de erro, indica falta de memória (ENOMEM).
  u.u_error = ENOMEM;
  return(-1);
}

// Função nseg: Calcula o número mínimo de segmentos necessários para um tamanho N.
nseg(n)
{
  // Usa aritmética de bits para calcular ceil((N+127)/128).
  return((n+127)>>7); // (n+127) >> 7 é equivalente a Math.ceil(n / 128.0)
}