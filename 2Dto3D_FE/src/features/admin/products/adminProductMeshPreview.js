const identityKey = item => `${item.nodeIndex}:${item.meshIndex}:${item.primitiveIndex}`;
const validHex = value => typeof value === 'string' && /^#[\da-f]{6}$/i.test(value);

/** Admin private previews are valid for every catalog status; public delivery has its own ACTIVE-only guard. */
export function canUseSavedAdminPreview(preview, productId, status) {
  return preview?.productId === Number(productId)
    && ['PENDING', 'ACTIVE', 'INACTIVE'].includes(status)
    && Boolean(preview.gltf);
}

/** Resolve a viewer raycast to the exact Backend occurrence mapped to that GLTF primitive. */
export function findMappedOccurrenceIdentity(mappedObjects, selectedObject) {
  if (!selectedObject || !(mappedObjects instanceof Map)) return null;
  for (const [identity, object] of mappedObjects) {
    if (object === selectedObject) return identity;
  }
  return null;
}

/** Clone the loaded scene before applying admin-selected colors; never mutate GLTF source materials. */
export function createColorizedMeshPreview(gltf, sourceMappedObjects, draft, colors) {
  if (!gltf?.scene) return { gltf, mappedObjects: new Map() };

  const scene = gltf.scene.clone(true);
  const sourceObjects = [];
  const clonedObjects = [];
  gltf.scene.traverse(object => sourceObjects.push(object));
  scene.traverse(object => clonedObjects.push(object));
  const cloneBySource = new Map(sourceObjects.map((object, index) => [object, clonedObjects[index]]));
  const rowsByIdentity = new Map((draft?.meshes || []).map(mesh => [identityKey(mesh), mesh]));
  const colorsById = new Map((colors || []).map(color => [Number(color.colorId), color]));
  const mappedObjects = new Map();

  for (const [identity, sourceObject] of sourceMappedObjects || []) {
    const clonedObject = cloneBySource.get(sourceObject);
    if (!clonedObject) continue;
    mappedObjects.set(identity, clonedObject);
    const row = rowsByIdentity.get(identity);
    const color = row ? colorsById.get(Number(row.defaultColorId)) : null;
    if (!color || !validHex(color.hexCode) || !clonedObject.isMesh) continue;
    const sourceMaterials = Array.isArray(clonedObject.material) ? clonedObject.material : [clonedObject.material];
    const previewMaterials = sourceMaterials.map(material => {
      const copy = material.clone();
      if (copy.color?.set) copy.color.set(color.hexCode);
      return copy;
    });
    clonedObject.material = Array.isArray(clonedObject.material) ? previewMaterials : previewMaterials[0];
  }

  return { gltf: { ...gltf, scene }, mappedObjects };
}
