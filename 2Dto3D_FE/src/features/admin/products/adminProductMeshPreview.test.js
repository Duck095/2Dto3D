import assert from 'node:assert/strict';
import test from 'node:test';
import { BoxGeometry, Mesh, MeshStandardMaterial, Scene } from 'three';
import { canUseSavedAdminPreview, createColorizedMeshPreview, findMappedOccurrenceIdentity } from './adminProductMeshPreview.js';

test('saved Admin preview remains usable for every valid product status', () => {
  const preview = { productId: 6, gltf: { scene: {} } };
  for (const status of ['PENDING', 'ACTIVE', 'INACTIVE']) {
    assert.equal(canUseSavedAdminPreview(preview, 6, status), true, `${status} must retain private Admin preview`);
  }
  assert.equal(canUseSavedAdminPreview(preview, 7, 'INACTIVE'), false);
  assert.equal(canUseSavedAdminPreview({ ...preview, gltf: null }, 6, 'INACTIVE'), false);
  assert.equal(canUseSavedAdminPreview(preview, 6, 'UNKNOWN'), false);
});

test('colorized mesh preview applies selected default color to a clone without mutating source GLB', () => {
    const sourceScene = new Scene();
    const sourceMaterial = new MeshStandardMaterial({ color: '#ffffff' });
    const sourceMesh = new Mesh(new BoxGeometry(), sourceMaterial);
    sourceScene.add(sourceMesh);
    const gltf = { scene: sourceScene, parser: { associations: new Map() } };
    const identity = '0:0:0';

    const result = createColorizedMeshPreview(gltf, new Map([[identity, sourceMesh]]), {
      meshes: [{ nodeIndex: 0, meshIndex: 0, primitiveIndex: 0, customizable: true, defaultColorId: 8 }],
    }, [{ colorId: 8, hexCode: '#22aaff' }]);

    const previewMesh = result.mappedObjects.get(identity);
    assert.notEqual(previewMesh, sourceMesh);
    assert.notEqual(previewMesh.material, sourceMaterial);
    assert.equal(previewMesh.material.color.getHexString(), '22aaff');
    assert.equal(sourceMaterial.color.getHexString(), 'ffffff');
});

test('colorized mesh preview preserves original material when the selected palette color is absent', () => {
    const sourceScene = new Scene();
    const sourceMesh = new Mesh(new BoxGeometry(), new MeshStandardMaterial({ color: '#ffffff' }));
    sourceScene.add(sourceMesh);
    const identity = '0:0:0';
    const result = createColorizedMeshPreview({ scene: sourceScene }, new Map([[identity, sourceMesh]]), {
      meshes: [{ nodeIndex: 0, meshIndex: 0, primitiveIndex: 0, customizable: true, defaultColorId: 8 }],
    }, []);

    assert.equal(result.mappedObjects.get(identity).material.color.getHexString(), 'ffffff');
    assert.notEqual(result.gltf.scene, sourceScene);
});

test('viewer raycast maps to the exact primitive occurrence rather than a mesh name', () => {
    const firstPrimitive = new Mesh(new BoxGeometry(), new MeshStandardMaterial());
    const secondPrimitive = new Mesh(new BoxGeometry(), new MeshStandardMaterial());
    const mapped = new Map([
      ['0:4:0', firstPrimitive],
      ['0:4:1', secondPrimitive],
    ]);

    assert.equal(findMappedOccurrenceIdentity(mapped, secondPrimitive), '0:4:1');
    assert.equal(findMappedOccurrenceIdentity(mapped, new Mesh()), null);
    assert.equal(findMappedOccurrenceIdentity(mapped, null), null);
});

test('live color preview applies each occurrence default color without mutating source GLB', () => {
    const sourceScene = new Scene();
    const sourceFirst = new Mesh(new BoxGeometry(), new MeshStandardMaterial({ color: '#ffffff' }));
    const sourceSecond = new Mesh(new BoxGeometry(), new MeshStandardMaterial({ color: '#ffffff' }));
    sourceScene.add(sourceFirst, sourceSecond);
    const gltf = { scene: sourceScene };
    const mapped = new Map([['0:4:0', sourceFirst], ['0:4:1', sourceSecond]]);
    const draft = { meshes: [
      { nodeIndex: 0, meshIndex: 4, primitiveIndex: 0, customizable: true, defaultColorId: 8 },
      { nodeIndex: 0, meshIndex: 4, primitiveIndex: 1, customizable: false, defaultColorId: 9 },
    ] };

    const preview = createColorizedMeshPreview(gltf, mapped, draft, [
      { colorId: 8, hexCode: '#22aaff' }, { colorId: 9, hexCode: '#ff5500' },
    ]);
    assert.equal(preview.mappedObjects.get('0:4:0').material.color.getHexString(), '22aaff');
    assert.equal(preview.mappedObjects.get('0:4:1').material.color.getHexString(), 'ff5500');
    assert.equal(sourceFirst.material.color.getHexString(), 'ffffff');
    assert.equal(sourceSecond.material.color.getHexString(), 'ffffff');
});
