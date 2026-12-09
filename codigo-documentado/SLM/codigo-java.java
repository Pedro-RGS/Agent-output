package org.nbgit;

import java.beans.PropertyChangeListener;
import java.beans.PropertyChangeSupport;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.nbgit.util.GitUtils;
import org.netbeans.modules.versioning.spi.VersioningSupport;
import org.openide.filesystems.FileObject;
import org.openide.filesystems.FileUtil;
import org.openide.util.RequestProcessor;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;

/**
 * Classe de utilidade para integração com controle de versão Git.
 * Esta classe gerencia o acesso ao repositório local e fornece informações 
 * sobre o estado dos arquivos versionados dentro do ambiente NetBeans/NBD.
 */
public class Git {

    // Constantes estáticas de exibição e propriedades
    public static final String GIT_OUTPUT_TAB_TITLE = org.openide.util.NbBundle.getMessage(Git.class, "CTL_Git_DisplayName");
    public static final String PROP_ANNOTATIONS_CHANGED = "annotationsChanged";
    public static final String PROP_VERSIONED_FILES_CHANGED = "versionedFilesChanged";
    public static final String PROP_CHANGESET_CHANGED = "changesetChanged";
    
    // Logger para registro de eventos e erros relacionados ao Git.
    public static final Logger LOG = Logger.getLogger("org.nbgit");

    /** 
     * Constante que combina vários status possíveis de um arquivo no contexto do Git.
     * É usada para verificar se um arquivo possui múltiplos tipos de alterações (ex: modificado localmente E removido).
     */
    private static final int STATUS_DIFFABLE =
            StatusInfo.STATUS_VERSIONED_UPTODATE |
            StatusInfo.STATUS_VERSIONED_MODIFIEDLOCALLY |
            StatusInfo.STATUS_VERSIONED_MODIFIEDINREPOSITORY |
            StatusInfo.STATUS_VERSIONED_CONFLICT |
            StatusInfo.STATUS_VERSIONED_MERGE |
            StatusInfo.STATUS_VERSIONED_REMOVEDINREPOSITORY |
            StatusInfo.STATUS_VERSIONED_MODIFIEDINREPOSITORY |
            StatusInfo.STATUS_VERSIONED_MODIFIEDINREPOSITORY;

    // Suporte a propriedade de evento para notificar ouvintes sobre mudanças no status do Git.
    private final PropertyChangeSupport support = new PropertyChangeSupport(this);
    // Cache interno para armazenar o status dos arquivos, evitando chamadas repetidas ao sistema de versão.
    private final StatusCache statusCache = new StatusCache(this);
    
    // Mapa para rastrear processadores de requisição (RequestProcessor) por URL/identificador.
    private HashMap<String, RequestProcessor> processorsToUrl;

    // Mapeamento de diretórios raiz (File) para seus objetos Repository do JGit.
    private final Map<File, Repository> repos = new HashMap<File, Repository>();
    
    // Instância singleton estática da classe Git.
    private static Git instance;

    /**
     * Construtor privado, pois esta classe é projetada para ser um Singleton.
     */
    private Git() {
        // Inicialização de recursos se necessário (por exemplo, carregamento do estado inicial).
    }

    /**
     * Retorna a única instância da classe Git (Singleton pattern).
     * @return A instância estática de Git.
     */
    public static synchronized Git getInstance() {
        if (instance == null) {
            instance = new Git();
        }
        return instance;
    }

    /**
     * Obtém ou inicializa o objeto Repository JGit para um determinado diretório raiz (root).
     * Se o repositório ainda não tiver sido acessado para este diretório, ele será inicializado.
     * @param root O arquivo representando o diretório raiz do projeto Git.
     * @return O objeto Repository associado ao `root`.
     */
    public Repository getRepository(File root) {
        Repository repo = repos.get(root);

        if (repo == null) {
            // Define o caminho esperado para o diretório .git dentro do root.
            final File gitDir = new File(root, Constants.DOT_GIT);
            try {
                // Tenta inicializar um novo objeto Repository a partir do diretório .git.
                repo = new Repository(gitDir);
                repos.put(root, repo);
            } catch (IOException ex) {
                // Captura exceção se não for um repositório Git válido ou houver erro de I/O.
                // O objeto 'repo' permanecerá nulo ou o código seguirá com um estado inicial que pode ser tratado como não-Git.
            }
        }

        return repo;
    }

    /**
     * Retorna a instância do cache de status dos arquivos gerenciados pelo Git.
     * @return O objeto StatusCache.
     */
    public StatusCache getStatusCache() {
        return statusCache;
    }

    /**
     * Verifica se um arquivo é considerado administrativo (ex: o próprio .git).
     * Considera tanto o nome do arquivo quanto a estrutura de diretórios.
     * @param file O objeto File a ser verificado.
     * @return true se for um diretório administrativo, false caso contrário.
     */
    public boolean isAdministrative(File file) {
        String name = file.getName();
        // Chama a versão por nome e garante que o alvo é um diretório.
        return isAdministrative(name) && file.isDirectory();
    }

    /**
     * Verifica se um determinado nome de arquivo é administrativo (e.g., ".git").
     * @param fileName O nome do arquivo/diretório.
     * @return true se o nome for reconhecido como administrativo, false caso contrário.
     */
    public boolean isAdministrative(String fileName) {
        return fileName.equals(".git");
    }

    /**
     * Verifica se um arquivo está sendo gerenciado pelo sistema de versionamento Git (e não é parte do próprio metadado Git).
     * @param file O objeto File a ser verificado.
     * @return true se o arquivo for rastreado pelo Git e não fizer parte dos arquivos internos de metadados do Git.
     */
    public boolean isManaged(File file) {
        // Verifica se o proprietário é um VCS Git e se o utilitário GitUtils confirma que não faz parte da metadata interna do Git.
        return VersioningSupport.getOwner(file) instanceof GitVCS && !GitUtils.isPartOfGitMetadata(file);
    }

    /**
     * Percorre os pais de um arquivo para encontrar o diretório mais alto (topmost) 
     * que é considerado um ponto raiz gerenciado pelo Git e não está proibido de escaneamento.
     * @param file O objeto File inicial para busca no topo da hierarquia.
     * @return O File representativo do ponto mais alto gerenciado, ou null se nenhum for encontrado.
     */
    public File getTopmostManagedParent(File file) {
        // Se o arquivo atual já estiver dentro de metadados Git, pule para o pai que contém o .git.
        if (GitUtils.isPartOfGitMetadata(file)) {
            for (; file != null; file = file.getParentFile()) {
                if (isAdministrative(file)) {
                    file = file.getParentFile(); // Move um nível acima do .git
                    break;
                }
            }
        }
        
        // Busca o diretório mais alto que é gerenciado e não está em área de exclusão de scan.
        File topmost = null;
        for (; file != null; file = file.getParentFile()) {
            if (org.netbeans.modules.versioning.util.Utils.isScanForbidden(file)) {
                break; // Para se encontrar um diretório proibido de escaneamento.
            }
            // Verifica se o diretório pai possui um .git que pode ser escrito/verificado.
            if (new File(file, ".git").canWrite()) {
                topmost = file;
                break; // Encontrou o ponto mais alto válido.
            }
        }
        return topmost;
    }

    /**
     * Determina o MIME Type de um arquivo, ajustando a lógica se ele for versionado pelo Git.
     * @param file O objeto File cujo MIME Type deve ser determinado.
     * @return Uma String representando o tipo MIME do arquivo (ex: "text/plain", "application/octet-stream").
     */
    public String getMimeType(File file) {
        // Converte o objeto File para um FileObject que pode acessar informações de sistema de arquivos.
        FileObject fo = FileUtil.toFileObject(file);
        String foMime;
        if (fo == null) {
            foMime = "content/unknown"; // Tipo desconhecido se não for um FileObject válido.
        } else {
            foMime = fo.getMIMEType();
            // Trata o caso em que o MIME type padrão é "unknown".
            if ("content/unknown".equals(foMime))
            {
                foMime = "text/plain"; // Assume texto puro por padrão se for desconhecido.
            }
        }
        
        // Se o arquivo NÃO estiver versionado pelo Git, retorna o MIME Type obtido do FileObject.
        if ((statusCache.getStatus(file).getStatus() & StatusInfo.STATUS_VERSIONED) == 0) {
            // Se for binário (segundo utilitário específico), usa "application/octet-stream", senão, usa o MIME type.
            return GitUtils.isFileContentBinary(file) ? "application/octet-stream" : foMime;
        } else {
            // Caso contrário (se estiver versionado), retorna diretamente o MIME Type do FileObject.
            return foMime;
        }
    }

    /**
     * Dispara um evento de propriedade indicando que os arquivos versionados foram alterados, 
     * notificando todos os ouvintes registrados.
     */
    public void versionedFilesChanged() {
        support.firePropertyChange(PROP_VERSIONED_FILES_CHANGED, null, null);
    }

    /**
     * Dispara um evento de propriedade indicando que as anotações (annotations) foram atualizadas.
     * Isso notifica os componentes da UI para atualizar a exibição das anotações.
     */
    public void refreshAllAnnotations() {
        support.firePropertyChange(PROP_ANNOTATIONS_CHANGED, null, null);
    }

    /**
     * Dispara um evento de propriedade indicando que o conjunto de mudanças (changeset) foi alterado.
     * @param repository O repositório específico associado à mudança detectada.
     */
    public void changesetChanged(File repository) {
        support.firePropertyChange(PROP_CHANGESET_CHANGED, repository, null);
    }

    /**
     * Adiciona um novo ouvinte de propriedades (listener) para receber notificações sobre mudanças no estado do Git.
     * @param listener O PropertyChangeListener a ser adicionado.
     */
    public void addPropertyChangeListener(PropertyChangeListener listener) {
        support.addPropertyChangeListener(listener);
    }

    /**
     * Remove um ouvinte de propriedades registrado anteriormente.
     * @param listener O PropertyChangeListener a ser removido.
     */
    public void removePropertyChangeListener(PropertyChangeListener listener) {
        support.removePropertyChangeListener(listener);
    }

    /**
     * Obtém o arquivo original (revision base) de um arquivo na cópia de trabalho, substituindo-o
     * pelo seu conteúdo original e deletando a versão original do sistema de arquivos local.
     * Esta operação deve ser feita com cautela.
     * @param workingCopy O caminho do arquivo na cópia de trabalho (working copy).
     * @param originalFile O destino onde o arquivo original será restaurado/copiado.
     */
    public void getOriginalFile(File workingCopy, File originalFile) {
        StatusInfo info = statusCache.getStatus(workingCopy);
        LOG.log(Level.FINE, "getOriginalFile: {0} {1}", new Object[]{workingCopy, info});

        // Verifica se há alguma diferença detectável no estado do Git.
        if ((info.getStatus() & STATUS_DIFFABLE) == 0) {
            return; // Nada a fazer se o status for "uptodate" em todos os aspectos.
        }
        try {
            // Obtém a revisão base (original) do arquivo atual.
            File original = GitUtils.getFileRevision(workingCopy, GitRepository.REVISION_BASE);
            if (original == null) {
                return; // Não foi possível determinar o arquivo de revisão base.
            }
            // Copia os streams do arquivo original para o destino e fecha ambos.
            org.netbeans.modules.versioning.util.Utils.copyStreamsCloseAll(new FileOutputStream(originalFile), new FileInputStream(original));
            original.delete(); // Deleta a versão original do sistema de arquivos local após cópia bem-sucedida.
        } catch (IOException e) {
            // Loga um aviso se houver falha ao acessar ou copiar o arquivo original.
            Logger.getLogger(Git.class.getName()).log(Level.INFO, "Não foi possível obter o arquivo original", e);
        }
    }

    /**
     * Obtém o RequestProcessor padrão (sem especificar um URL).
     * @return O Processador de Requisição para qualquer contexto URL.
     */
    public RequestProcessor getRequestProcessor() {
        return getRequestProcessor((String) null);
    }

    /**
     * Sobrecarga que obtém o RequestProcessor usando o caminho absoluto do arquivo como chave.
     * @param file O objeto File para obter o contexto de URL/caminho.
     * @return O Processador de Requisição específico para aquele arquivo.
     */
    public RequestProcessor getRequestProcessor(File file) {
        return getRequestProcessor(file.getAbsolutePath());
    }

    /**
     * Obtém ou cria um RequestProcessor associado a uma URL específica (ou "ANY_URL").
     * Esta funcionalidade garante que o componente de UI receba o processador correto para interagir com o Git.
     * @param url A URL/identificador único que caracteriza o contexto da requisição. Se for null, usa "ANY_URL".
     * @return O RequestProcessor associado ao dado URL.
     */
    public RequestProcessor getRequestProcessor(String url) {
        // Inicializa o mapa se for a primeira vez que chamamos este método.
        if (processorsToUrl == null) {
            processorsToUrl = new HashMap<String, RequestProcessor>();
        }
        
        String key;
        if (url != null) {
            key = url; // Usa o URL fornecido como chave.
        } else {
            key = "ANY_URL"; // Usa uma chave genérica se nenhum URL for fornecido.
        }
        
        RequestProcessor rp = processorsToUrl.get(key);
        if (rp == null) {
            // Cria um novo Processador de Requisição para esta combinação ÚNICA de contexto/URL.
            rp = new RequestProcessor("Git - " + key, 1, true);
            processorsToUrl.put(key, rp);
        }
        return rp;
    }

    /**
     * Limpa o cache de processadores de requisição para uma URL específica, se ela existir no mapa.
     * @param url A URL/identificador que deve ser removido do cache.
     */
    public void clearRequestProcessor(String url) {
        if (processorsToUrl != null && url != null) {
            processorsToUrl.remove(url);
        }
    }
}