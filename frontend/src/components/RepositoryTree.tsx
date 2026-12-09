import "./RepositoryTree.scss";
import { memo, useEffect, useState } from "react";
import { pathRelevance, relevanceColor, relevanceLabel, validRelevance } from "../api/searchHighlights";
import type { FileChange, RepositoryTreeNode } from "../types/git";

type Props = {
  node: RepositoryTreeNode;
  onFileClick: (node: RepositoryTreeNode, change?: FileChange) => void;
  selectedPath?: string;
  changes?: FileChange[];
  depth?: number;
  aiPaths?: string[];
  aiMatchesOnly?: boolean;
  aiRelevance?: Record<string, number>;
  aiReasons?: Record<string, string>;
  refactoredPaths?: string[];
  refactoringTypes?: Record<string, string[]>;
};

function changeForPath(path: string, changes: FileChange[]) {
  return changes.find((change) => change.newPath === path || change.oldPath === path);
}

function parentPath(path: string) {
  const slash = path.lastIndexOf("/");
  return slash === -1 ? "" : path.slice(0, slash);
}

function deletedDirectlyUnder(path: string, changes: FileChange[]) {
  return changes.filter(
    (change) => change.changeType === "DELETE" && change.oldPath && parentPath(change.oldPath) === path,
  );
}

function directoryHasChanges(path: string, changes: FileChange[]) {
  const prefix = path ? `${path}/` : "";
  return changes.some((change) =>
    Boolean(change.newPath?.startsWith(prefix) || change.oldPath?.startsWith(prefix)),
  );
}



const EMPTY_PATHS: string[] = [];
const EMPTY_SCORES: Record<string, number> = {};

function RepositoryTree({ node, onFileClick, selectedPath, changes = [], depth = 0, refactoredPaths = [], refactoringTypes = {}, aiPaths = EMPTY_PATHS, aiMatchesOnly = false, aiRelevance = EMPTY_SCORES, aiReasons = {} }: Props) {
  const isDirectory = node.type === "DIRECTORY";
  const isRoot = depth === 0 && !node.name;
  const change = !isDirectory ? changeForPath(node.path, changes) : undefined;
  const directoryChanged = isDirectory && directoryHasChanges(node.path, changes);
  const changeClass = change ? `change-${change.changeType.toLowerCase()}` : "";

  const [collapsedPaths, setCollapsedPaths] = useState<Set<string>>(
    () => new Set()
  );
  const aiCount = new Set(aiPaths.filter(path => isDirectory ? (!node.path || path.startsWith(`${node.path}/`)) : path === node.path)).size;
  useEffect(() => {
    if (aiCount || (selectedPath && selectedPath.startsWith(`${node.path}/`))) setCollapsedPaths(previous => previous.size ? new Set() : previous);
  }, [aiCount, aiPaths, selectedPath, node.path]);
  const collapsed = collapsedPaths.has(node.path);
  const relevance = pathRelevance(aiRelevance, node.path, isDirectory);

  function toggleFolder(path: string) {
    setCollapsedPaths(previous => {
      const next = new Set(previous);

      if (next.has(path)) {
        next.delete(path);
      } else {
        next.add(path);
      }

      return next;
    });
  }

  if (aiMatchesOnly && !isRoot && !aiCount) return null;

  return (
    <div>
      {!isRoot && (
        <div
          className={`tree-row ${validRelevance(relevance) ? "tree-ai-reviewed" : ""} ${aiCount ? "tree-ai-match" : ""} ${changeClass} ${directoryChanged ? "directory-changed" : ""}`}
          style={{ paddingLeft: `${depth * 18}px`, "--ai-highlight": relevanceColor(relevance)} as React.CSSProperties}
        >
          {isDirectory ? (
            <span className="directory-label" style={{ cursor: "pointer" }} onClick={() => toggleFolder(node.path)}>
              <span aria-hidden="true">{collapsed? "▸" : "▾"}</span> {node.name}/ {aiCount > 0 && <span className="tree-ai-badge" title="Files relevant to your search">✦ {aiCount}{validRelevance(relevance) ? ` · ${relevanceLabel(relevance)}` : ""}</span>}
              </span>

          ) : (
            <button
              type="button"
              className={`file-link ${selectedPath === node.path ? "selected" : ""}`}
              onClick={() => onFileClick(node, change)}
              disabled={node.type === "SUBMODULE"}
              title={aiReasons[node.path] ? `${node.path}\nAI assessment of retrieved code: ${aiReasons[node.path]}` : node.path}
            >
              <span className="file-icon" aria-hidden="true">•</span><span className="file-name">{node.name}</span>
              {refactoredPaths.includes(node.path) && (refactoringTypes[node.path] ?? ["REFACTORING"]).slice(0, 2).map(type => <span key={type} className="change-badge refactored-badge" title="Select this file to inspect the refactoring">{type.replaceAll("_", " ")}</span>)}
              {(refactoringTypes[node.path]?.length ?? 0) > 2 && <span className="change-badge refactored-badge">+{refactoringTypes[node.path].length - 2}</span>}
              {aiCount > 0 && <span className="tree-ai-badge" title={aiReasons[node.path] ? `AI assessment of retrieved code: ${aiReasons[node.path]}` : undefined}>{validRelevance(relevance) ? `✦ ${relevanceLabel(relevance)}` : "✦ Candidate"}</span>}
              {change && <span className={`change-badge ${changeClass}`}>{change.changeType}</span>}
            </button>
          )}
        </div>
      )}
      {!collapsed && node.children?.map((child) => (
        <RepositoryTree
          key={`${child.type}:${child.path}`}
          node={child}
          onFileClick={onFileClick}
          selectedPath={selectedPath}
          changes={changes}
          aiPaths={aiPaths}
          aiMatchesOnly={aiMatchesOnly}
          aiRelevance={aiRelevance}
          aiReasons={aiReasons}
          refactoredPaths={refactoredPaths}
          refactoringTypes={refactoringTypes}
          depth={isRoot ? depth : depth + 1}
        />
      ))}
      {isDirectory && !aiMatchesOnly && deletedDirectlyUnder(node.path, changes).map((change) => {
        const path = change.oldPath!;
        const name = path.split("/").pop() ?? path;
        const ghostDepth = isRoot ? depth : depth + 1;
        return (
          <div
            key={`deleted:${path}`}
            className="tree-row change-delete deleted-ghost"
            style={{ paddingLeft: `${ghostDepth * 18}px` }}
            title={`${path} was deleted in this commit`}
          >
            <button
              type="button"
              className={`file-link deleted-file ${selectedPath === path ? "selected" : ""}`}
              onClick={() => onFileClick({ name, path, type: "FILE", children: [] }, change)}
            >
              <span className="file-icon" aria-hidden="true">×</span> {name}
              <span className="change-badge change-delete">DELETE</span>
            </button>
          </div>
        );
      })}
    </div>
  );
}

export default memo(RepositoryTree);
