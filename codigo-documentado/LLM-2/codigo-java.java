```java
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
 * Classe principal de gerenciamento do Git na integração com o NetBeans (nbgit).
 * Implementa o padrão Singleton para gerenciar repositórios, ouvintes de propriedades,
 * cache de status e filas de processamento de requisições.
 */
public class Git {

    /** Título exibido na aba de saída do Git no NetBeans. */
    public static final String GIT_OUTPUT_TAB_TITLE = org.openide.util.NbBundle.getMessage(Git.class, "CTL_Git_DisplayName");
    
    /** Nome da propriedade disparada quando as anotações visuais de arquivos mudam. */
    public static final String PROP_ANNOTATIONS_CHANGED = "annotationsChanged";
    
    /** Nome da propriedade disparada quando a lista de arquivos versionados é alterada. */
    public static final String PROP_VERSIONED_FILES_CHANGED = "versionedFilesChanged";
    
    /** Nome da propriedade disparada quando há alterações no conjunto de mudanças (changeset). */
    public static final String PROP_CHANGESET_CHANGED = "changesetChanged";
    
    /** Logger para registro de eventos do módulo nbgit. */
    public static final Logger LOG = Logger.getLogger("org.nbgit");
    
    /**
     * Máscara de bits que representa os status de arquivos que podem ser comparados (diffable).
     * Inclui arquivos atualizados, modificados localmente/remotamente, em conflito, em mesclagem ou removidos.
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

    /** Suporte para notificação de mudanças de propriedades JavaBeans. */
    private final PropertyChangeSupport support = new PropertyChangeSupport(this);
    
    /** Cache de status dos arquivos controlados pelo Git. */
    private final StatusCache statusCache = new StatusCache(this);
    
    /** Mapeamento entre URLs/chaves e os processadores de requisições assíncronas (RequestProcessor). */
    private HashMap<String, RequestProcessor> processorsToUrl;

    /** Cache de instâncias de repositórios JGit mapeados por seu diretório raiz. */
    private final Map<File, Repository> repos = new HashMap<File, Repository>();
    
    /** Instância única da classe Git (Singleton). */
    private static Git instance;

    /**
     * Construtor privado para garantir a implementação do padrão Singleton.
     */
    private Git() {
    }

    /**
     * Retorna a instância única da classe {@link Git}.
     * 
     * @return Instância global do Git.
     */
    public static synchronized Git getInstance() {
        if (instance == null) {
            instance = new Git();
        }
        return instance;
    }

    /**
     * Obtém ou inicializa um repositório JGit a partir de seu diretório raiz.
     *
     * @param root O diretório raiz do projeto/repositório.
     * @return A instância do {@link Repository} do JGit correspondente, ou null se falhar a leitura.
     */
    public Repository getRepository(File root) {
        Repository repo = repos.get(root);

        if (repo == null) {
            // Cria a referência para a pasta interna ".git"
            final File gitDir = new File(root, Constants.DOT_GIT);
            try {
                repo = new Repository(gitDir);
                repos.put(root, repo); // Armazena no cache local
            } catch (IOException ex) {
                // Trata a exceção em silêncio se não for possível instanciar o repositório
            }
        }

        return repo;
    }

    /**
     * Retorna o gerenciador de cache de status dos arquivos.
     *
     * @return Instância do {@link StatusCache}.
     */
    public StatusCache getStatusCache() {
        return statusCache;
    }

    /**
     * Verifica se o arquivo informado é um diretório administrativo do Git.
     *
     * @param file Arquivo ou diretório a ser verificado.
     * @return true se for o diretório ".git", false caso contrário.
     */
    public boolean isAdministrative(File file) {
        String name = file.getName();
        return isAdministrative(name) && file.isDirectory();
    }

    /**
     * Verifica se o nome do arquivo corresponde ao nome da pasta administrativa do Git.
     *
     * @param fileName Nome do arquivo ou diretório.
     * @return true se o nome for ".git".
     */
    public boolean isAdministrative(String fileName) {
        return fileName.equals(".git");
    }

    /**
     * Verifica se determinado arquivo é gerenciado pelo plugin Git do NetBeans
     * e não faz parte dos metadados internos do Git.
     *
     * @param file Arquivo a ser testado.
     * @return true se o arquivo for gerenciado pelo GitVCS.
     */
    public boolean isManaged(File file) {
        return VersioningSupport.getOwner(file) instanceof GitVCS && !GitUtils.isPartOfGitMetadata(file);
    }

    /**
     * Localiza o diretório pai mais alto na hierarquia que esteja sob controle de versão do Git.
     *
     * @param file Arquivo ou diretório inicial.
     * @return O diretório raiz gerenciado pelo Git mais distante, ou null se não for encontrado.
     */
    public File getTopmostManagedParent(File file) {
        // Se o arquivo faz parte dos metadados do Git, navega para fora da pasta administrativa
        if (GitUtils.isPartOfGitMetadata(file)) {
            for (; file != null; file = file.getParentFile()) {
                if (isAdministrative(file)) {
                    file = file.getParentFile();
                    break;
                }
            }
        }
        
        File topmost = null;
        // Percorre os diretórios pai em busca da raiz do repositório contendo ".git" gravável
        for (; file != null; file = file.getParentFile()) {
            if (org.netbeans.modules.versioning.util.Utils.isScanForbidden(file)) {
                break; // Interrompe a busca se o escaneamento do diretório for proibido pelo NetBeans
            }
            if (new File(file, ".git").canWrite()) {
                topmost = file;
                break;
            }
        }
        return topmost;
    }

    /**
     * Determina o tipo MIME de um arquivo, levando em consideração o estado de versionamento
     * e o conteúdo (se é binário ou texto).
     *
     * @param file O arquivo a ter o tipo MIME identificado.
     * @return String contendo o tipo MIME (ex: "text/plain", "application/octet-stream").
     */
    public String getMimeType(File file) {
        FileObject fo = FileUtil.toFileObject(file);
        String foMime;
        
        if (fo == null) {
            foMime = "content/unknown";
        } else {
            foMime = fo.getMIMEType();
            if ("content/unknown".equals(foMime)) {
                foMime = "text/plain"; // Define padrão texto plano para tipos desconhecidos do NetBeans
            }
        }
        
        // Se o arquivo não for versionado, valida se seu conteúdo é binário
        if ((statusCache.getStatus(file).getStatus() & StatusInfo.STATUS_VERSIONED) == 0) {
            return GitUtils.isFileContentBinary(file) ? "application/octet-stream" : foMime;
        } else {
            return foMime;
        }
    }

    /**
     * Notifica os ouvintes que a lista de arquivos versionados foi alterada.
     */
    public void versionedFilesChanged() {
        support.firePropertyChange(PROP_VERSIONED_FILES_CHANGED, null, null);
    }

    /**
     * Notifica os ouvintes que as anotações dos arquivos devem ser atualizadas na interface gráfica.
     */
    public void refreshAllAnnotations() {
        support.firePropertyChange(PROP_ANNOTATIONS_CHANGED, null, null);
    }

    /**
     * Notifica os ouvintes que o conjunto de alterações (changeset) de um repositório mudou.
     *
     * @param repository Diretório do repositório modificado.
     */
    public void changesetChanged(File repository) {
        support.firePropertyChange(PROP_CHANGESET_CHANGED, repository, null);
    }

    /**
     * Adiciona um ouvinte para alterações de propriedades.
     *
     * @param listener Ouvinte a ser adicionado.
     */
    public void addPropertyChangeListener(PropertyChangeListener listener) {
        support.addPropertyChangeListener(listener);
    }

    /**
     * Remove um ouvinte de alterações de propriedades.
     *
     * @param listener Ouvinte a ser removido.
     */
    public void removePropertyChangeListener(PropertyChangeListener listener) {
        support.removePropertyChangeListener(listener);
    }

    /**
     * Recupera o conteúdo original da revisão BASE de um arquivo da cópia de trabalho (working copy)
     * e o escreve no arquivo de destino especificado.
     *
     * @param workingCopy Arquivo atual da cópia de trabalho.
     * @param originalFile Arquivo de destino que receberá o conteúdo da versão base original.
     */
    public void getOriginalFile(File workingCopy, File originalFile) {
        StatusInfo info = statusCache.getStatus(workingCopy);
        LOG.log(Level.FINE, "getOriginalFile: {0} {1}", new Object[]{workingCopy, info});
        
        // Verifica se o arquivo tem um status elegível para geração de diff
        if ((info.getStatus() & STATUS_DIFFABLE) == 0) {
            return;
        }
        try {
            // Busca a revisão BASE do arquivo via utilitários do Git
            File original = GitUtils.getFileRevision(workingCopy, GitRepository.REVISION_BASE);
            if (original == null) {
                return;
            }
            // Copia o fluxo de dados da versão original para o arquivo de destino e fecha os streams
            org.netbeans.modules.versioning.util.Utils.copyStreamsCloseAll(new FileOutputStream(originalFile), new FileInputStream(original));
            original.delete(); // Remove o arquivo temporário criado para a revisão
        } catch (IOException e) {
            Logger.getLogger(Git.class.getName()).log(Level.INFO, "Unable to get original file", e);
        }
    }

    /**
     * Obtém o processador de requisições padrão (chave padrão "ANY_URL").
     *
     * @return {@link RequestProcessor} para operações genéricas em segundo plano.
     */
    public RequestProcessor getRequestProcessor() {
        return getRequestProcessor((String) null);
    }

    /**
     * Obtém o processador de requisições associado ao caminho de um arquivo.
     *
     * @param file Arquivo cujo caminho completo será usado como chave.
     * @return {@link RequestProcessor} associado ao caminho do arquivo.
     */
    public RequestProcessor getRequestProcessor(File file) {
        return getRequestProcessor(file.getAbsolutePath());
    }

    /**
     * Obtém ou cria um {@link RequestProcessor} de thread única para execução de tarefas assíncronas 
     * associadas a uma URL ou chave específica.
     *
     * @param url A URL ou identificador de chave. Se nulo, utiliza a chave padrão "ANY_URL".
     * @return O {@link RequestProcessor} correspondente à chave fornecida.
     */
    public RequestProcessor getRequestProcessor(String url) {
        if (processorsToUrl == null) {
            processorsToUrl = new HashMap<String, RequestProcessor>();
        }
        String key;
        if (url != null) {
            key = url;
        } else {
            key = "ANY_URL";
        }
        
        RequestProcessor rp = processorsToUrl.get(key);
        if (rp == null) {
            // Cria um novo RequestProcessor com 1 thread e permissão para interromper tarefas pendentes
            rp = new RequestProcessor("Git - " + key, 1, true);
            processorsToUrl.put(key, rp);
        }
        return rp;
    }

    /**
     * Remove do cache o processador de requisições associado a uma URL.
     *
     * @param url A chave/URL do processador a ser removido.
     */
    public void clearRequestProcessor(String url) {
        if (processorsToUrl != null && url != null) {
            processorsToUrl.remove(url);
        }
    }
}

```