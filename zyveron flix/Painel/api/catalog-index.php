<?php
declare(strict_types=1);
namespace MaxTv;

function catalogStorage(\PDO $state): \PDO {
    $databases=$state->query('PRAGMA database_list')->fetchAll(\PDO::FETCH_ASSOC);
    foreach ($databases as $entry) {
        if ($entry['name'] !== 'main' || $entry['file'] === '') continue;
        $db=new \PDO('sqlite:'.dirname($entry['file']).'/catalog-index.sqlite',null,null,[\PDO::ATTR_ERRMODE=>\PDO::ERRMODE_EXCEPTION]);
        $db->exec('PRAGMA busy_timeout=5000');
        if (strtolower((string)$db->query('PRAGMA journal_mode')->fetchColumn())!=='wal') $db->query('PRAGMA journal_mode=WAL')->closeCursor();
        return $db;
    }
    return $state; // In-memory adapters used by the contract tests.
}

// Recognize record boundaries across arbitrary cURL chunks. json_decode validates
// the contents of each object, including nesting, escapes and UTF-8.
final class CatalogArrayReader {
    private $state = 'start';
    private $record = '';
    private $depth = 0;
    private $quoted = false;
    private $escape = false;
    private $accept;
    public function __construct(callable $accept) { $this->accept = $accept; }
    public function put(string $chunk): void {
        $size = strlen($chunk);
        for ($i=0; $i<$size;) {
            if ($this->state === 'object') {
                $from = $i;
                while ($i < $size && $this->depth > 0) {
                    if ($this->escape) { $this->escape=false; $i++; continue; }
                    $i += strcspn($chunk, $this->quoted ? '"\\' : '"{}[]', $i);
                    if ($i >= $size) break;
                    $char = $chunk[$i++];
                    if ($this->quoted && $char === '\\') $this->escape = true;
                    elseif ($char === '"') $this->quoted = !$this->quoted;
                    elseif ($char === '{' || $char === '[') $this->depth++;
                    else $this->depth--;
                }
                $this->record .= substr($chunk, $from, $i-$from);
                if (strlen($this->record) > 1048576) reject(502,'Um registro do catálogo excedeu 1 MiB.');
                if ($this->depth === 0) {
                    $row=json_decode($this->record,true,64);
                    if (!is_array($row) || json_last_error() !== JSON_ERROR_NONE) $this->invalid();
                    ($this->accept)($row);
                    $this->record=''; $this->state='after';
                }
                continue;
            }
            $i += strspn($chunk, " \n\r\t", $i);
            if ($i === $size) break;
            $char = $chunk[$i++];
            if ($this->state === 'start' && $char === '[') $this->state='first';
            elseif (($this->state==='first' || $this->state==='next') && $char==='{') {
                $this->state='object'; $this->record='{'; $this->depth=1;
            } elseif (($this->state==='first' || $this->state==='after') && $char===']') $this->state='end';
            elseif ($this->state==='after' && $char===',') $this->state='next';
            else $this->invalid();
        }
    }
    public function finish(): void { if ($this->state !== 'end') $this->invalid(); }
    private function invalid(): void { reject(502,'O provedor entregou uma lista JSON inválida ou incompleta.'); }
}

function catalogFold(string $s): string {
    static $map=[];
    if (!$map) foreach (['a'=>'áàãâäÁÀÃÂÄ','e'=>'éèêëÉÈÊË','i'=>'íìîïÍÌÎÏ','o'=>'óòõôöÓÒÕÔÖ','u'=>'úùûüÚÙÛÜ','c'=>'çÇ','n'=>'ñÑ'] as $base=>$letters)
        foreach (preg_split('//u',$letters,-1,PREG_SPLIT_NO_EMPTY) as $letter) $map[$letter]=$base;
    return strtr(strtr(preg_replace('/\p{Mn}+/u','',$s) ?? $s,$map),'ABCDEFGHIJKLMNOPQRSTUVWXYZ','abcdefghijklmnopqrstuvwxyz');
}

final class CatalogIndex {
    // Only include fresh categories belonging to this exact account and media type.
    public function partial(string $account,string $kind,array $categories,string $query,int $limit): array {
        $found=[]; $needle=catalogFold($query);
        if ($needle==='') return [];
        $q=$this->db->prepare('SELECT data FROM catalog_rows WHERE scope=? AND scope IN
            (SELECT scope FROM catalog_scopes WHERE expires>?) AND instr(mx_fold(search_text),?)>0 ORDER BY seq LIMIT ?');
        foreach ($categories as $cat) {
            $id=text($cat['category_id']??'');
            if ($id==='') continue;
            $scope=hash('sha256',serialize(['msx-index-v1',$account,$kind,$id]));
            $q->execute([$scope,time(),$needle,$limit]);
            foreach ($q->fetchAll(\PDO::FETCH_COLUMN) as $raw) {
                $item=json_decode($raw,true,64,JSON_THROW_ON_ERROR);
                $found[$item['id']]=$item;
                if (count($found)>=$limit) break 2;
            }
        }
        return array_values($found);
    }
    private $db;
    private $scope;
    public function __construct(\PDO $db, string $account, string $kind, string $category) {
        $this->db=$db;
        $db->sqliteCreateFunction('mx_fold',__NAMESPACE__.'\\catalogFold',1);
        $this->scope=hash('sha256',serialize(['msx-index-v1',$account,$kind,$category]));
        $db->exec('CREATE TABLE IF NOT EXISTS catalog_scopes(scope TEXT PRIMARY KEY, expires INTEGER NOT NULL)');
        $db->exec('CREATE TABLE IF NOT EXISTS catalog_rows(scope TEXT NOT NULL, item_id TEXT NOT NULL, seq INTEGER NOT NULL,
            name TEXT NOT NULL, search_text TEXT NOT NULL, added INTEGER NOT NULL, data TEXT NOT NULL, PRIMARY KEY(scope,item_id))');
        $db->exec('CREATE INDEX IF NOT EXISTS catalog_by_added ON catalog_rows(scope,added DESC,seq)');
        $db->exec('CREATE INDEX IF NOT EXISTS catalog_by_name ON catalog_rows(scope,name COLLATE NOCASE,seq)');
    }
    private function fresh(int $grace=0): bool {
        $s=$this->db->prepare('SELECT 1 FROM catalog_scopes WHERE scope=? AND expires>?');
        $s->execute([$this->scope,time()-$grace]); return (bool)$s->fetchColumn();
    }
    public function cachedPage(array $input, string $category='', int $grace=0): ?array {
        if (!$this->fresh($grace)) return null;
        $page=$this->page($input,$category);
        $page['stale']=$grace>0 && !$this->fresh();
        return $page;
    }
    public function ensure(string $kind,string $category,array $names,callable $stream): bool {
        if ($this->fresh()) return true;
        $lock=null;
        if ($category==='') {
            $file=$this->db->query('PRAGMA database_list')->fetch(\PDO::FETCH_ASSOC)['file'] ?? '';
            if ($file!=='') $lock=fopen(dirname($file).'/.build-'.$this->scope.'.lock','c');
        }
        try {
            if ($lock && !flock($lock,LOCK_EX)) reject(503,'Atualização do catálogo ocupada.');
            return $this->build($kind,$category,$names,$stream);
        } finally { if ($lock) fclose($lock); }
    }
    private function build(string $kind,string $category,array $names,callable $stream): bool {
        if ($this->fresh()) return true;
        $db=$this->db;
        $db->exec('PRAGMA temp_store=FILE');
        $db->exec('CREATE TEMP TABLE catalog_build(item_id TEXT PRIMARY KEY,seq INTEGER,name TEXT,search_text TEXT,added INTEGER,data TEXT)');
        try {
            // Only the connection-private temporary database is written during download.
            // Playback, rate limits and other accounts can still use the main database.
            $db->beginTransaction();
            $write=$db->prepare('INSERT OR IGNORE INTO temp.catalog_build VALUES(?,?,?,?,?,?)');
            $ordinal=0;
            $reader=new CatalogArrayReader(static function(array $row) use($kind,$category,$names,$write,&$ordinal) {
                $id=text($row[$kind==='series'?'series_id':'stream_id'] ?? '');
                if (!ctype_digit($id) || ($category!=='' && text($row['category_id'] ?? '')!==$category)) return;
                $item=mediaItem($kind,$row,$names);
                $lookup=$item['name'].' '.$item['genre'].' '.$item['category'];
                $write->execute([$id,$ordinal++,$item['name'],catalogFold($lookup),$item['added'],
                    json_encode($item,JSON_UNESCAPED_UNICODE|JSON_UNESCAPED_SLASHES|JSON_INVALID_UTF8_SUBSTITUTE|JSON_THROW_ON_ERROR)]);
            });
            $download=tmpfile();
            if (!$download) reject(503,'Armazenamento temporário indisponível.');
            try {
                $stream(static function(string $chunk) use($download){
                    if (fwrite($download,$chunk)!==strlen($chunk)) reject(503,'Espaço temporário insuficiente.');
                });
                rewind($download);
                while (!feof($download)) {
                    $chunk=fread($download,65536);
                    if ($chunk===false) reject(503,'Falha ao ler o catálogo temporário.');
                    $reader->put($chunk);
                }
            } finally { fclose($download); }
            $reader->finish();
            unset($reader,$write);
            $db->commit();
            $db->beginTransaction();
            // First write acquires the main database lock before swapping the full snapshot.
            $s=$db->prepare('INSERT OR IGNORE INTO catalog_scopes VALUES(?,0)'); $s->execute([$this->scope]);
            if ($this->fresh()) { $db->commit(); return true; }
            $s=$db->prepare('DELETE FROM catalog_rows WHERE scope=?'); $s->execute([$this->scope]);
            $s=$db->prepare('INSERT INTO catalog_rows SELECT ?,item_id,seq,name,search_text,added,data FROM temp.catalog_build');
            $s->execute([$this->scope]);
            $lifetime=$kind==='live' ? 600 : ($category==='' ? 14400 : 3600);
            $s=$db->prepare('INSERT OR REPLACE INTO catalog_scopes VALUES(?,?)'); $s->execute([$this->scope,time()+$lifetime]);
            // Bound cleanup work per import, including rarely visited subscriber accounts.
            $expired=$db->query('SELECT scope FROM catalog_scopes WHERE expires < '.(time()-86400).' LIMIT 4')->fetchAll(\PDO::FETCH_COLUMN);
            foreach ($expired as $old) {
                $s=$db->prepare('DELETE FROM catalog_rows WHERE scope=?'); $s->execute([$old]);
                $s=$db->prepare('DELETE FROM catalog_scopes WHERE scope=?'); $s->execute([$old]);
            }
            $db->commit();
            return true;
        } catch (\Throwable $e) {
            if ($db->inTransaction()) $db->rollBack();
            $transient=$e instanceof Failure && in_array($e->getCode(),[502,503,504],true)
                || $e instanceof \PDOException && in_array((int)($e->errorInfo[1] ?? 0),[5,6],true);
            if ($transient && $this->fresh(1800)) return false;
            throw $e;
        } finally {
            unset($reader,$write,$s);
            $db->exec('DROP TABLE temp.catalog_build');
        }
    }
    public function page(array $input,string $category=''): array {
        $query=trim(field($input,'query',160));
        $maxLimit=field($input,'categoryId',64)!==''?500:60;
        $offset=max(0,(int)field($input,'offset',12,'0')); $limit=max(1,min($maxLimit,(int)field($input,'limit',6,'24')));
        $byName=field($input,'sort',12)==='name';
        $where='scope=?'; $params=[$this->scope];
        if ($category!=='') {
            $where.=" AND json_extract(data,'$.categoryId')=?";
            $params[]=$category;
        }
        if ($query!=='') { $where.=' AND instr(mx_fold(search_text),?)>0'; $params[]=catalogFold($query); }
        $order=$byName ? 'name COLLATE NOCASE,seq' : 'added DESC,seq';
        $this->db->beginTransaction();
        try {
            $s=$this->db->prepare('SELECT COUNT(*) FROM catalog_rows WHERE '.$where);
            $s->execute($params); $total=(int)$s->fetchColumn(); $s->closeCursor();
            $s=$this->db->prepare("SELECT data FROM catalog_rows WHERE $where ORDER BY $order LIMIT $limit OFFSET $offset");
            $s->execute($params); $items=[];
            while (($data=$s->fetchColumn())!==false) $items[]=json_decode($data,true,64,JSON_THROW_ON_ERROR);
            $this->db->commit();
        } finally { if ($this->db->inTransaction()) $this->db->rollBack(); }
        return ['items'=>$items,'total'=>$total,'offset'=>$offset,'limit'=>$limit,'stale'=>false];
    }
}
