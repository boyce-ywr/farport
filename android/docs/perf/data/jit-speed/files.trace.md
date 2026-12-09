trace window: 5378 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      92.1     1.14     4.79
AndroidOwner:measureAndLayout                           171      39.2     0.23     0.60
traversal                                                81      38.3     0.47     4.00
draw-VRI[MainActivity]                                   81      37.0     0.46     3.98
animation                                                75      28.7     0.38     0.79
compose:lazy:prefetch:execute:urgent                     38      27.4     0.72     1.05
input                                                    81      24.2     0.30     1.31
VRI[MainActivity]                                        81      23.8     0.29     1.30
Record View#draw()                                       81      19.9     0.25     1.05
compose:lazy:prefetch:measure                            55      18.2     0.33     0.60
AndroidOwner:draw                                        80      17.3     0.22     1.02
TextStringSimpleNode::measure                           108      17.1     0.16     0.36
postAndWait                                              81      15.9     0.20     3.69
compose:lazy:prefetch:compose                            55      15.2     0.28     0.35

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     758.6     9.37    16.04
Drawing  0.00  0.00 #.00 #.00                            81     745.2     9.20    15.84
eglSwapBuffersWithDamageKHR                              81     677.2     8.36    14.83
egl::Surface::swapWithDamage                             81     676.4     8.35    14.81
WindowSurfaceVk::swapImpl                                81     676.0     8.35    14.81
WindowSurfaceVk::present                                 81     675.7     8.34    14.80
QueuePresentKHR                                          81     669.8     8.27    14.74
flush commands                                           81      38.7     0.48     0.98
~GraphicBuffer                                           81      26.1     0.32     0.50
freeBuffer                                               81      26.0     0.32     0.50
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      21.2     0.13     0.50
queueBuffer                                             162      15.2     0.09     0.20
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       8.0     0.05     0.13
ContextVk::flushAndSubmitCommands                       162       6.6     0.04     0.10
